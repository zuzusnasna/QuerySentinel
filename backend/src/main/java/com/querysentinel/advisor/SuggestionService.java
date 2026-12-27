package com.querysentinel.advisor;

import com.querysentinel.advisor.ollama.LlmSwitch;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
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
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SuggestionService {

	private final QueryService queries;

	private final MeasurementRepository measurements;

	private final SuggestionRepository suggestions;

	private final SchemaReader schemaReader;

	private final RuleAdvisor advisor;

	private final SuggestionGuard guard;

	private final TeamDatabases databases;

	private final LlmAdvisor llm;

	private final LlmSwitch llmSwitch;

	private final TransactionTemplate transactions;

	private final int timeoutSeconds;

	SuggestionService(QueryService queries, MeasurementRepository measurements, SuggestionRepository suggestions,
			SchemaReader schemaReader, RuleAdvisor advisor, SuggestionGuard guard, TeamDatabases databases,
			LlmAdvisor llm, LlmSwitch llmSwitch, TransactionTemplate transactions, QsProperties properties) {
		this.queries = queries;
		this.measurements = measurements;
		this.suggestions = suggestions;
		this.schemaReader = schemaReader;
		this.advisor = advisor;
		this.guard = guard;
		this.databases = databases;
		this.llm = llm;
		this.llmSwitch = llmSwitch;
		this.transactions = transactions;
		this.timeoutSeconds = properties.measure().timeoutSeconds();
	}

	private record Analysis(String sql, Measurement baseline, Measurement current, Map<String, TableInfo> schema) {
	}

	private Analysis analyze(long teamId, long queryId) {
		MonitoredQuery query = queries.get(teamId, queryId);
		List<Measurement> baselines = measurements.findLatest(Kind.BASELINE, List.of(queryId));
		Measurement current = Stream
			.concat(measurements.findLatest(Kind.CURRENT, List.of(queryId)).stream(), slowest(baselines).stream())
			.max(Comparator.comparing(Measurement::getMeasuredAt))
			.orElseThrow(() -> ApiException.conflict("측정 결과가 없습니다. 먼저 기준을 측정하세요."));
		String sql = query.sql(current.getVariant());
		Measurement baseline = baselines.stream()
			.filter(each -> each.getVariant() == current.getVariant())
			.findFirst()
			.orElse(null);
		return new Analysis(sql, baseline, current, readSchema(databases.of(teamId), sql));
	}

	/** 지금 상태로 다시 분석한다. 이미 있던 같은 수정안은 검증 결과와 함께 남기고, 더는 나오지 않는 것은 내린다. */
	@Transactional
	public List<Suggestion> generate(long teamId, long queryId) {
		Analysis analysis = analyze(teamId, queryId);
		String sql = analysis.sql();
		Measurement current = analysis.current();
		List<Draft> drafts = advisor.advise(new AdvisorInput(sql, analysis.schema(), analysis.baseline(), current,
				matchingRows(databases.of(teamId), sql)))
			.stream()
			// 함수 인덱스는 MySQL과 PostgreSQL만. MariaDB는 문법이 다르다
			.filter(draft -> !draft.ruleCode().equals(FunctionIndexRule.CODE)
					|| databases.engine(teamId) == Engine.MYSQL || databases.engine(teamId) == Engine.POSTGRES)
			// 재작성의 결과 비교를 하지 못하는 DB에는 내지 않는다
			.filter(draft -> draft.rewrittenSql() == null || !databases.engine(teamId).isIndexOnly())
			.map(draft -> databases.engine(teamId) == Engine.POSTGRES ? forPostgres(draft, sql, analysis.schema()) : draft)
			.toList();
		// LLM에 다시 물을 때는 새 답이 올 때까지 이전 답을 남긴다
		boolean asksLlm = llmSwitch.isOn() && !databases.engine(teamId).isIndexOnly() && drafts.stream().allMatch(draft -> draft.type() == Suggestion.Type.CACHE);
		List<Suggestion> previous = suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
		previous.stream()
			.filter(suggestion -> drafts.stream().noneMatch(suggestion::isSameFix))
			.filter(suggestion -> !(asksLlm && suggestion.isFromLlm()))
			.forEach(Suggestion::supersede);

		List<Suggestion> result = new ArrayList<>();
		for (Draft draft : drafts) {
			Suggestion kept = previous.stream().filter(suggestion -> suggestion.isSameFix(draft)).findFirst().orElse(null);
			if (kept != null) {
				kept.refresh(draft, current);
			}
			result.add(suggestions.save(kept != null ? kept
					: new Suggestion(queryId, current.getVariant(), draft, current,
							guard.check(sql, draft.ddl(), draft.rewrittenSql()))));
		}
		return result;
	}

	private Draft forPostgres(Draft draft, String sql, Map<String, TableInfo> schema) {
		return draft.ddl() == null ? draft : draft.withDdl(IndexDdl.forPostgresLike(draft.ddl(), sql, schema));
	}

	/**
	 * 로컬 LLM에 수정안 하나를 묻는다. 몇 분 걸릴 수 있어, 답을 기다리는 동안에는 트랜잭션을 열지 않는다.
	 * @param attempts 이번 요청에서 앞서 받았지만 쓸 수 없던 답들
	 * @param failedRules 실측에서 효과가 없던 규칙의 수정안. 이것만 있으면 LLM의 답을 쓴다
	 */
	public LlmFix askLlm(long teamId, long queryId, List<LlmAttempt> attempts, Set<Long> failedRules) {
		Analysis analysis = analyze(teamId, queryId);
		LlmAdvisor.Answer answer = llm.ask(analysis.sql(), analysis.schema(), analysis.current(), attempts);
		return transactions.execute(status -> saveAnswer(queryId, analysis, answer, failedRules, attempts.isEmpty()));
	}

	/**
	 * @param suggestion 쓸 만한 답이 없으면 null이고, 그 이유가 message에 있다
	 * @param content 모델이 낸 답 그대로
	 * @param finished 다시 물을 필요가 없으면 참
	 */
	public record LlmFix(Suggestion suggestion, String message, String content, boolean finished) {
	}

	private LlmFix saveAnswer(long queryId, Analysis analysis, LlmAdvisor.Answer answer, Set<Long> failedRules, boolean first) {
		List<Suggestion> previous = suggestions.findByQueryIdAndSupersededFalseOrderById(queryId);
		if (previous.stream()
			.anyMatch(each -> !each.isFromLlm() && each.getType() != Suggestion.Type.CACHE && !failedRules.contains(each.getId()))) {
			return new LlmFix(null, "답을 기다리는 동안 규칙이 수정안을 찾아 LLM의 답은 쓰지 않았습니다.", null, true);
		}
		Draft draft = answer.draft();
		Suggestion kept = draft == null ? null
				: previous.stream().filter(each -> each.isSameFix(draft)).findFirst().orElse(null);
		// 다시 물은 답이 쓸 수 없으면, 방금 실측한 앞의 답과 그 실패 이유를 계속 보여 준다
		if (draft != null || first) {
			previous.stream().filter(each -> each.isFromLlm() && each != kept).forEach(Suggestion::supersede);
		}
		if (draft == null) {
			return new LlmFix(null, answer.message(), answer.content(), answer.gaveUp());
		}
		if (kept != null) {
			kept.refresh(draft, analysis.current());
			return new LlmFix(kept, null, answer.content(), false);
		}
		return new LlmFix(suggestions.save(new Suggestion(queryId, analysis.current().getVariant(), draft, analysis.current(),
				guard.check(analysis.sql(), draft.ddl(), draft.rewrittenSql()))), null, answer.content(), false);
	}

	public Suggestion get(long teamId, long id) {
		return suggestions.findOfTeam(id, teamId)
			.orElseThrow(() -> ApiException.notFound("수정안을 찾을 수 없습니다: " + id));
	}

	/** 지금 쓸 수 있는 수정안과, 이미 적용해 효과를 기록한 수정안 */
	public List<Suggestion> findShown(long teamId, long queryId) {
		queries.get(teamId, queryId);
		return suggestions.findShown(queryId);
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
			try (ResultSet rs = statement.executeQuery(database.engine().write(count))) {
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
