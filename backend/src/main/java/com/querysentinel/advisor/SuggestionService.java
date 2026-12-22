package com.querysentinel.advisor;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

	private final SqlDatabase targetDatabase;

	private final String targetSchema;

	SuggestionService(QueryService queries, MeasurementRepository measurements, SuggestionRepository suggestions,
			SchemaReader schemaReader, RuleAdvisor advisor, SuggestionGuard guard, SqlDatabase targetDatabase,
			QsProperties properties) {
		this.queries = queries;
		this.measurements = measurements;
		this.suggestions = suggestions;
		this.schemaReader = schemaReader;
		this.advisor = advisor;
		this.guard = guard;
		this.targetDatabase = targetDatabase;
		this.targetSchema = properties.target().schema();
	}

	/** 지금 상태로 다시 분석한다. 이미 있던 같은 수정안은 검증 결과와 함께 남기고, 더는 나오지 않는 것은 내린다. */
	@Transactional
	public List<Suggestion> generate(long queryId) {
		MonitoredQuery query = queries.get(queryId);
		Measurement baseline = latest(queryId, Kind.BASELINE);
		Measurement current = latest(queryId, Kind.CURRENT);
		if (current == null || (baseline != null && baseline.getId() > current.getId())) {
			current = baseline;
		}
		if (current == null) {
			throw ApiException.conflict("측정 결과가 없습니다. 먼저 기준을 측정하세요.");
		}

		List<Draft> drafts = advisor
			.advise(new AdvisorInput(query.getExecutableSql(), readSchema(query), baseline, current));
		List<Suggestion> previous = suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
		previous.stream()
			.filter(suggestion -> drafts.stream().noneMatch(suggestion::isSameFix))
			.forEach(Suggestion::supersede);

		List<Suggestion> result = new ArrayList<>();
		for (Draft draft : drafts) {
			Suggestion kept = previous.stream().filter(suggestion -> suggestion.isSameFix(draft)).findFirst().orElse(null);
			result.add(kept != null ? kept
					: suggestions.save(new Suggestion(queryId, draft, current.getPlan(),
							guard.check(query.getExecutableSql(), draft.ddl(), draft.rewrittenSql()))));
		}
		return result;
	}

	public Suggestion get(long id) {
		return suggestions.findById(id).orElseThrow(() -> ApiException.notFound("수정안을 찾을 수 없습니다: " + id));
	}

	public List<Suggestion> findActive(long queryId) {
		queries.get(queryId);
		return suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
	}

	private Measurement latest(long queryId, Kind kind) {
		return measurements.findFirstByQueryIdAndKindOrderByIdDesc(queryId, kind).orElse(null);
	}

	private Map<String, TableInfo> readSchema(MonitoredQuery query) {
		try (Connection connection = targetDatabase.open()) {
			return schemaReader.read(connection, targetSchema, SelectParser.parse(query.getExecutableSql()).tables());
		}
		catch (SQLException e) {
			throw new IllegalStateException("대상 스키마를 읽지 못했습니다.", e);
		}
	}

}
