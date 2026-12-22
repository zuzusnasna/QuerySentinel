package com.querysentinel.diagnose;

import com.querysentinel.common.ApiException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 진단 결과를 팀마다 최근 것만 남긴다. 올린 파일은 저장하지 않는다. */
@Component
class DiagnosisStore {

	record Diagnosis(long id, String name, LocalDateTime createdAt, String createdBy, Report report) {
	}

	/** 목록에 보일 만큼만 */
	record Summary(long id, String name, Report.Kind kind, LocalDateTime createdAt, String createdBy, int queries, int high,
			int medium, int low) {
	}

	private record Row(long id, String name, LocalDateTime createdAt, String createdBy, String report) {
	}

	private static final int KEPT = 20;

	private final JdbcClient jdbc;

	private final JsonMapper json;

	DiagnosisStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	@Transactional
	public Diagnosis save(long teamId, String name, String username, Report report) {
		LocalDateTime now = LocalDateTime.now();
		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.sql("""
				INSERT INTO diagnosis (team_id, name, kind, created_at, created_by, queries, high, medium, low, report)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
			.params(teamId, name, report.kind().name(), now, username, report.queries(), report.count("HIGH"),
					report.count("MEDIUM"), report.count("LOW"), json.writeValueAsString(report))
			.update(key);
		jdbc.sql("""
				DELETE FROM diagnosis WHERE team_id = ? AND id <= (SELECT id FROM (
				  SELECT id FROM diagnosis WHERE team_id = ? ORDER BY id DESC LIMIT 1 OFFSET ?) oldest)""")
			.params(teamId, teamId, KEPT)
			.update();
		return new Diagnosis(key.getKey().longValue(), name, now, username, report);
	}

	List<Summary> recent(long teamId) {
		return jdbc.sql("""
				SELECT id, name, kind, created_at, created_by, queries, high, medium, low
				FROM diagnosis WHERE team_id = ? ORDER BY id DESC""").param(teamId).query(Summary.class).list();
	}

	Diagnosis get(long teamId, long id) {
		Row row = jdbc.sql("SELECT id, name, created_at, created_by, report FROM diagnosis WHERE id = ? AND team_id = ?")
			.params(id, teamId)
			.query(Row.class)
			.optional()
			.orElseThrow(() -> ApiException.notFound("진단 결과가 없습니다: " + id));
		return new Diagnosis(row.id(), row.name(), row.createdAt(), row.createdBy(), json.readValue(row.report(), Report.class));
	}

}
