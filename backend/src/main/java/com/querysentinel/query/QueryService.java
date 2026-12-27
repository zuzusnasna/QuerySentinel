package com.querysentinel.query;

import com.querysentinel.common.InvalidSqlException;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 감시 쿼리. 팀이 다르면 없는 것으로 답한다. 측정, 수정안, 검증도 모두 여기서 팀을 확인한다. */
@Service
public class QueryService {

	private final MonitoredQueryRepository repository;

	private final TeamDatabases databases;

	QueryService(MonitoredQueryRepository repository, TeamDatabases databases) {
		this.repository = repository;
		this.databases = databases;
	}

	/** @param paramSets 파라미터 세트. 비어 있으면 파라미터가 없는 쿼리로 본다 */
	public MonitoredQuery register(long teamId, String name, String sql, List<List<Object>> paramSets) {
		String trimmedName = name.strip();
		if (repository.existsByTeamIdAndNameAndActiveTrue(teamId, trimmedName)) {
			throw ApiException.conflict("같은 이름의 쿼리가 이미 있습니다: " + trimmedName);
		}
		TeamDatabase database = databases.of(teamId);
		String readable = read(database, sql.strip());
		List<QueryVariant> variants = (paramSets.isEmpty() ? List.of(List.<Object>of()) : paramSets).stream()
			.map(params -> new QueryVariant(params, executable(readable, params)))
			.toList();
		if (variants.stream().map(QueryVariant::sql).distinct().count() < variants.size()) {
			throw ApiException.badRequest("같은 파라미터 세트가 두 번 있습니다.");
		}
		variants.forEach(variant -> explain(database, variant.sql()));
		return repository.save(new MonitoredQuery(teamId, trimmedName, readable, variants));
	}

	private static String read(TeamDatabase database, String sql) {
		try {
			return database.engine().read(sql);
		}
		catch (InvalidSqlException e) {
			throw ApiException.badRequest(e.getMessage());
		}
	}

	private static String executable(String sql, List<Object> params) {
		try {
			return SelectParser.parse(SqlText.bind(sql, params)).sql();
		}
		catch (InvalidSqlException e) {
			throw ApiException.badRequest(e.getMessage());
		}
	}

	public List<MonitoredQuery> findAll(long teamId) {
		return repository.findByTeamIdAndActiveTrueOrderById(teamId);
	}

	public MonitoredQuery get(long teamId, long id) {
		return repository.findByIdAndTeamIdAndActiveTrue(id, teamId)
			.orElseThrow(() -> ApiException.notFound("쿼리를 찾을 수 없습니다: " + id));
	}

	/** 삭제한 쿼리의 지난 기록을 읽을 때 쓴다. */
	public MonitoredQuery getIncludingInactive(long teamId, long id) {
		return repository.findByIdAndTeamId(id, teamId).orElseThrow(() -> ApiException.notFound("쿼리를 찾을 수 없습니다: " + id));
	}

	@Transactional
	public void deactivate(long teamId, long id) {
		get(teamId, id).deactivate();
	}

	/** null은 정하지 않는다는 뜻이다. 다음 점검부터 적용된다. */
	@Transactional
	public MonitoredQuery configure(long teamId, long id, Double warnMs, Double failMs, String owner) {
		if (warnMs != null && failMs != null && warnMs >= failMs) {
			throw ApiException.badRequest("경고 시간은 실패 시간보다 짧아야 합니다.");
		}
		MonitoredQuery query = get(teamId, id);
		query.configure(warnMs, failMs, owner == null || owner.isBlank() ? null : owner.strip());
		return query;
	}

	/** 없는 테이블이나 컬럼은 측정 때가 아니라 등록할 때 알려준다. */
	private void explain(TeamDatabase database, String sql) {
		try (Connection connection = database.target().open(database.schema());
				Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(10);
			if (database.engine() == Engine.SQLSERVER) {
				statement.execute("SET SHOWPLAN_XML ON");
				try {
					statement.execute(database.engine().write(sql));
				}
				finally {
					statement.execute("SET SHOWPLAN_XML OFF");
				}
			}
			else {
				statement.execute((database.engine() == Engine.ORACLE ? "EXPLAIN PLAN FOR " : "EXPLAIN ") + database.engine().write(sql));
			}
		}
		catch (SQLException e) {
			throw ApiException.badRequest("대상 DB에서 실행할 수 없는 쿼리입니다: " + e.getMessage());
		}
	}

}
