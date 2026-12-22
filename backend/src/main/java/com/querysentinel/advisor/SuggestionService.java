package com.querysentinel.advisor;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SuggestionService {

	private final QueryService queries;

	private final MeasurementRepository measurements;

	private final SuggestionRepository suggestions;

	private final SchemaReader schemaReader;

	private final RuleAdvisor advisor;

	private final SuggestionGuard guard;

	private final TeamDatabases databases;

	private final int timeoutSeconds;

	SuggestionService(QueryService queries, MeasurementRepository measurements, SuggestionRepository suggestions,
			SchemaReader schemaReader, RuleAdvisor advisor, SuggestionGuard guard, TeamDatabases databases,
			QsProperties properties) {
		this.queries = queries;
		this.measurements = measurements;
		this.suggestions = suggestions;
		this.schemaReader = schemaReader;
		this.advisor = advisor;
		this.guard = guard;
		this.databases = databases;
		this.timeoutSeconds = properties.measure().timeoutSeconds();
	}

	/** 지금 상태로 다시 분석한다. 이미 있던 같은 수정안은 검증 결과와 함께 남기고, 더는 나오지 않는 것은 내린다. */
	@Transactional
	public List<Suggestion> generate(long teamId, long queryId) {
		MonitoredQuery query = queries.get(teamId, queryId);
		List<Measurement> baselines = measurements.findLatest(Kind.BASELINE, List.of(queryId));
		Measurement current = Stream
			.concat(measurements.findLatest(Kind.CURRENT, List.of(queryId)).stream(), slowest(baselines).stream())
			.max(Comparator.comparing(Measurement::getMeasuredAt))
			.orElse(null);
		if (current == null) {
			throw ApiException.conflict("측정 결과가 없습니다. 먼저 기준을 측정하세요.");
		}

		int variant = current.getVariant();
		String sql = query.sql(variant);
		Measurement baseline = baselines.stream().filter(each -> each.getVariant() == variant).findFirst().orElse(null);

		TeamDatabase database = databases.of(teamId);
		List<Draft> drafts = advisor.advise(new AdvisorInput(sql, readSchema(database, sql), baseline, current,
				matchingRows(database, sql)));
		List<Suggestion> previous = suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
		previous.stream()
			.filter(suggestion -> drafts.stream().noneMatch(suggestion::isSameFix))
			.forEach(Suggestion::supersede);

		List<Suggestion> result = new ArrayList<>();
		for (Draft draft : drafts) {
			Suggestion kept = previous.stream().filter(suggestion -> suggestion.isSameFix(draft)).findFirst().orElse(null);
			if (kept != null) {
				kept.refresh(draft, current.getPlan());
			}
			result.add(suggestions.save(kept != null ? kept
					: new Suggestion(queryId, variant, draft, current.getPlan(),
							guard.check(sql, draft.ddl(), draft.rewrittenSql()))));
		}
		return result;
	}

	public Suggestion get(long teamId, long id) {
		return suggestions.findOfTeam(id, teamId)
			.orElseThrow(() -> ApiException.notFound("수정안을 찾을 수 없습니다: " + id));
	}

	public List<Suggestion> findActive(long teamId, long queryId) {
		queries.get(teamId, queryId);
		return suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
	}

	private static Optional<Measurement> slowest(List<Measurement> measured) {
		return measured.stream().max(Comparator.comparingDouble(Measurement::getExecTimeMs));
	}

	/** 예상 조회 행 수를 계산하려고 조건에 맞는 행을 센다. 세지 못해도 수정안은 만든다. */
	private Long matchingRows(TeamDatabase database, String sql) {
		String count = RowPrediction.countSql(SelectParser.parse(sql).select());
		if (count == null) {
			return null;
		}
		try (Connection connection = database.target().open(database.schema());
				Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(count)) {
				return rs.next() ? rs.getLong(1) : null;
			}
		}
		catch (SQLException e) {
			return null;
		}
	}

	private Map<String, TableInfo> readSchema(TeamDatabase database, String sql) {
		try (Connection connection = database.target().open()) {
			return schemaReader.read(connection, database.schema(), SelectParser.parse(sql).tables());
		}
		catch (SQLException e) {
			throw new IllegalStateException("대상 스키마를 읽지 못했습니다.", e);
		}
	}

}
