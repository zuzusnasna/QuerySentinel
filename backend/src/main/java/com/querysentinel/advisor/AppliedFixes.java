package com.querysentinel.advisor;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.DdlSyntax;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamTurns;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 사람이 대상 DB나 앱에 적용한 수정안의 실제 효과. 도구가 직접 적용하지는 않는다. */
@Service
public class AppliedFixes {

	/** before가 null이면 수정안을 만들 때의 값이 없고, rows가 null이면 읽은 행을 다 세지 못한 것이다. */
	public record AppliedFix(LocalDateTime appliedAt, String appliedBy, Double beforeMs, Long beforeRows, double afterMs,
			Long afterRows, Double timeImprovementPct, Double rowsImprovementPct) {

		AppliedFix(LocalDateTime appliedAt, String appliedBy, Double beforeMs, Long beforeRows, double afterMs,
				Long afterRows) {
			this(appliedAt, appliedBy, beforeMs, beforeRows, afterMs, afterRows, improvement(beforeMs, afterMs),
					improvement(beforeRows, afterRows));
		}

		private static Double improvement(Number before, Number after) {
			return before == null || after == null || before.doubleValue() <= 0 ? null
					: (before.doubleValue() - after.doubleValue()) / before.doubleValue() * 100;
		}

	}

	private static final Duration MAX_WAIT = Duration.ofSeconds(20);

	private static final Pattern TABLE = Pattern.compile("(?:ON|TABLE) `([^`]+)`");

	/** IndexDdl이 만든 문장에서 인덱스마다 컬럼 목록을 꺼낸다. */
	private static final Pattern COLUMNS = Pattern.compile("INDEX `[^`]+`(?: ON `[^`]+`)? \\(((?:[^()]|\\(\\d+\\))+)\\)");

	private final SuggestionService suggestions;

	private final QueryService queries;

	private final QueryMeasurer measurer;

	private final TeamTurns turns;

	private final JdbcClient jdbc;

	AppliedFixes(SuggestionService suggestions, QueryService queries, QueryMeasurer measurer, TeamTurns turns,
			JdbcClient jdbc) {
		this.suggestions = suggestions;
		this.queries = queries;
		this.measurer = measurer;
		this.turns = turns;
		this.jdbc = jdbc;
	}

	public Optional<AppliedFix> find(long suggestionId) {
		return jdbc.sql("SELECT * FROM applied_fix WHERE suggestion_id = ?")
			.param(suggestionId)
			.query((rs, row) -> new AppliedFix(rs.getObject("applied_at", LocalDateTime.class), rs.getString("applied_by"),
					rs.getObject("before_ms", Double.class), rs.getObject("before_rows", Long.class),
					rs.getDouble("after_ms"), rs.getObject("after_rows", Long.class)))
			.optional();
	}

	public record RecentFix(long queryId, String name, double beforeMs, double afterMs, LocalDateTime appliedAt) {
	}

	/** 팀이 최근에 적용해 전후를 모두 잰 수정안 */
	public List<RecentFix> recent(long teamId) {
		return jdbc.sql("""
				SELECT q.id AS query_id, q.name, f.before_ms, f.after_ms, f.applied_at
				FROM applied_fix f
				JOIN suggestion s ON s.id = f.suggestion_id
				JOIN monitored_query q ON q.id = s.query_id
				WHERE q.team_id = ? AND q.active AND f.before_ms IS NOT NULL
				ORDER BY f.applied_at DESC LIMIT 3
				""").param(teamId).query(RecentFix.class).list();
	}

	/** 적용한 뒤의 쿼리를 대상 DB에서 재서 남긴다. 다시 부르면 다시 재서 바꾼다. */
	public Suggestion record(long teamId, long suggestionId, String username) {
		Suggestion suggestion = suggestions.get(teamId, suggestionId);
		MonitoredQuery query = queries.get(teamId, suggestion.getQueryId());
		if (suggestion.getType() == Suggestion.Type.CACHE) {
			throw ApiException.conflict("캐시는 앱에서 동작하므로 DB에서 효과를 측정할 수 없습니다.");
		}
		if (suggestion.getGuardStatus() == Suggestion.GuardStatus.REJECTED) {
			throw ApiException.conflict("안전 검사를 통과하지 못한 수정안입니다.");
		}
		String sql = suggestion.getType() == Suggestion.Type.REWRITE ? suggestion.getRewrittenSql()
				: query.sql(suggestion.getVariant());
		Measurement after = measure(teamId, query, sql);
		if (suggestion.getType() == Suggestion.Type.INDEX && !hasIndexes(suggestion.getDdl(), after.getIndexes())) {
			throw ApiException.conflict("대상 DB에 이 인덱스가 아직 없습니다. DDL을 적용한 뒤 다시 누르세요.");
		}
		jdbc.sql("""
				REPLACE INTO applied_fix (suggestion_id, applied_at, applied_by, before_ms, before_rows, after_ms, after_rows)
				VALUES (?, ?, ?, ?, ?, ?, ?)""")
			.params(suggestionId, LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS), username, suggestion.getSourceMs(),
					suggestion.getSourceRows(), after.getExecTimeMs(), after.isRowsPartial() ? null : after.getRowsExamined())
			.update();
		return suggestion;
	}

	private Measurement measure(long teamId, MonitoredQuery query, String sql) {
		try (TeamTurns.Turn turn = turns.tryAcquire(ClusterLock.Name.CHECK, teamId, MAX_WAIT)) {
			if (turn == null) {
				throw ApiException.conflict("다른 점검이 진행 중입니다. 끝난 뒤 다시 실행하세요.");
			}
			MeasuredValues values = measurer.measure(turn.database().target(), turn.database().schema(), sql);
			return new Measurement(query.getId(), Kind.CURRENT, values);
		}
		catch (MeasurementFailedException e) {
			throw ApiException.conflict("적용한 뒤의 쿼리를 측정하지 못했습니다: " + e.getMessage());
		}
	}

	/** 이름을 바꿔 만들었어도 같은 테이블에 같은 컬럼 순서로 시작하는 인덱스가 있으면 적용한 것으로 본다. */
	static boolean hasIndexes(String ddl, List<IndexInfo> existing) {
		return DdlSyntax.statements(ddl).stream().allMatch(statement -> hasIndexesOfOneTable(statement, existing));
	}

	private static boolean hasIndexesOfOneTable(String ddl, List<IndexInfo> existing) {
		Matcher table = TABLE.matcher(ddl);
		if (!table.find()) {
			return false;
		}
		// 식은 DB마다 다르게 저장해 이름으로 찾는다
		if (SuggestionGuard.isFunctionIndex(ddl)) {
			return existing.stream().anyMatch(index -> index.table().equalsIgnoreCase(table.group(1)) && ddl.contains("`" + index.name() + "`"));
		}
		return COLUMNS.matcher(ddl)
			.results()
			.map(found -> List.of(found.group(1).replace("`", "").replaceAll(" \\w+_pattern_ops", "").split(", ")))
			.allMatch(columns -> existing.stream()
				.anyMatch(index -> index.table().equalsIgnoreCase(table.group(1)) && index.startsWith(columns)));
	}

}
