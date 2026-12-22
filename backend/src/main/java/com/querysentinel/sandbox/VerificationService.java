package com.querysentinel.sandbox;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionGuard;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.judge.RegressionJudge;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.sandbox.Verification.Status;
import jakarta.annotation.PreDestroy;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** 수정안을 임시 스키마에 적용해 전후를 잰다. 한 번에 하나씩 백그라운드에서 돈다. */
@Service
public class VerificationService {

	private static final Logger log = LoggerFactory.getLogger(VerificationService.class);

	private static final int MAX_IMPACT_QUERIES = 10;

	private final SuggestionService suggestions;

	private final QueryService queries;

	private final SuggestionGuard guard;

	private final VerificationRepository verifications;

	private final MeasurementRepository measurements;

	private final QueryMeasurer measurer;

	private final SandboxSchema sandbox;

	private final SqlDatabase sandboxDatabase;

	private final RegressionJudge judge;

	private final int timeoutSeconds;

	private final ExecutorService worker = Executors.newSingleThreadExecutor();

	VerificationService(SuggestionService suggestions, QueryService queries, SuggestionGuard guard,
			VerificationRepository verifications, MeasurementRepository measurements, QueryMeasurer measurer,
			SandboxSchema sandbox, SqlDatabase sandboxDatabase, RegressionJudge judge, QsProperties properties) {
		this.suggestions = suggestions;
		this.queries = queries;
		this.guard = guard;
		this.verifications = verifications;
		this.measurements = measurements;
		this.measurer = measurer;
		this.sandbox = sandbox;
		this.sandboxDatabase = sandboxDatabase;
		this.judge = judge;
		this.timeoutSeconds = properties.measure().timeoutSeconds();
	}

	/** 같은 작업 스레드에서 정리해, 정리가 끝나기 전에 새 검증이 시작되지 않게 한다. */
	@EventListener(ApplicationReadyEvent.class)
	void recoverInterrupted() {
		for (Verification interrupted : verifications.findByStatusInOrderById(Status.IN_PROGRESS)) {
			interrupted.finish(Status.FAILED, "검증 중에 서버가 꺼졌습니다. 다시 실행하세요.");
			verifications.save(interrupted);
		}
		worker.execute(() -> {
			try {
				sandbox.dropLeftovers();
			}
			catch (DatabaseUnavailableException e) {
				log.warn("샌드박스 DB에 연결하지 못해 남은 스키마를 정리하지 못했습니다.");
			}
		});
	}

	public synchronized Verification request(long suggestionId) {
		Suggestion suggestion = suggestions.get(suggestionId);
		MonitoredQuery query = queries.get(suggestion.getQueryId());
		if (suggestion.getType() == Suggestion.Type.CACHE) {
			throw ApiException.conflict("캐싱 수정안은 샌드박스에서 검증할 수 없습니다.");
		}
		// 저장된 판정을 믿지 않고 실행 직전에 다시 검사한다
		String rejected = guard.check(query.getExecutableSql(), suggestion.getDdl(), suggestion.getRewrittenSql());
		if (rejected != null) {
			throw ApiException.conflict("안전장치가 차단한 수정안입니다: " + rejected);
		}
		Verification latest = verifications.findFirstBySuggestionIdOrderByIdDesc(suggestionId).orElse(null);
		if (latest != null && Status.IN_PROGRESS.contains(latest.getStatus())) {
			return latest;
		}
		Verification verification = verifications.save(new Verification(suggestionId));
		worker.execute(() -> run(verification.getId(), suggestion, query));
		return verification;
	}

	public Verification get(long id) {
		return verifications.findById(id).orElseThrow(() -> ApiException.notFound("검증을 찾을 수 없습니다: " + id));
	}

	private void run(long id, Suggestion suggestion, MonitoredQuery query) {
		Verification verification = get(id);
		verification.start();
		verification = verifications.save(verification);
		try {
			verify(verification, suggestion, query);
		}
		catch (SandboxSkippedException e) {
			verification.finish(Status.SKIPPED, e.getMessage());
		}
		catch (SQLException | MeasurementFailedException | DatabaseUnavailableException e) {
			verification.finish(Status.FAILED, "샌드박스에서 실행하지 못했습니다: " + e.getMessage());
		}
		catch (RuntimeException e) {
			log.error("검증 {} 실패", id, e);
			verification.finish(Status.FAILED, "검증 중 서버 오류가 발생했습니다. 로그를 확인하세요.");
		}
		finally {
			sandbox.drop(id);
		}
		verifications.save(verification);
	}

	private void verify(Verification verification, Suggestion suggestion, MonitoredQuery query) throws SQLException {
		String original = query.getExecutableSql();
		String fixed = suggestion.getRewrittenSql() == null ? original : suggestion.getRewrittenSql();
		Set<String> tables = SelectParser.parse(original).tables();

		String schema = sandbox.create(verification.getId(), tables);
		Measurement before = measure(query, Kind.SANDBOX_BEFORE, schema, original);
		if (suggestion.getDdl() != null) {
			applyIndex(verification, schema, suggestion.getDdl(), query, tables);
		}
		Measurement after = measure(query, Kind.SANDBOX_AFTER, schema, fixed);

		Boolean equivalent = null;
		if (suggestion.getRewrittenSql() != null) {
			equivalent = ResultFingerprint.of(sandboxDatabase, schema, original, timeoutSeconds)
				.equals(ResultFingerprint.of(sandboxDatabase, schema, fixed, timeoutSeconds));
		}
		verification.complete(before, after, equivalent);
	}

	/** 인덱스를 더하면서, 같은 테이블만 쓰는 다른 감시 쿼리의 전후와 인덱스 크기도 잰다. */
	private void applyIndex(Verification verification, String schema, String ddl, MonitoredQuery query,
			Set<String> tables) throws SQLException {
		Map<MonitoredQuery, Measurement> before = new LinkedHashMap<>();
		queries.findAll()
			.stream()
			.filter(other -> !other.getId().equals(query.getId()))
			.filter(other -> tables.containsAll(SelectParser.parse(other.getExecutableSql()).tables()))
			.limit(MAX_IMPACT_QUERIES)
			.forEach(other -> measureImpact(other, schema).ifPresent(measured -> before.put(other, measured)));
		long sizeBefore = sandbox.indexBytes(schema);

		sandbox.applyDdl(schema, ddl, tables);

		List<QueryImpact> impacts = new ArrayList<>();
		before.forEach((other, was) -> measureImpact(other, schema).ifPresent(now -> impacts
			.add(new QueryImpact(other.getId(), other.getName(), QueryImpact.effectOf(judge.judge(was, now)),
					was.getExecTimeMs(),
					now.getExecTimeMs(), was.getRowsExamined(), now.getRowsExamined()))));
		verification.recordIndexCost(impacts, sandbox.indexBytes(schema) - sizeBefore);
	}

	/** 다른 쿼리를 재지 못해도 이 수정안의 검증은 계속한다. 이 측정은 이력에 남기지 않는다. */
	private Optional<Measurement> measureImpact(MonitoredQuery query, String schema) {
		try {
			return Optional.of(new Measurement(query.getId(), Kind.SANDBOX_BEFORE,
					measurer.measure(sandboxDatabase, schema, query.getExecutableSql())));
		}
		catch (MeasurementFailedException e) {
			log.warn("쿼리 {}의 영향을 재지 못했습니다: {}", query.getId(), e.getMessage());
			return Optional.empty();
		}
	}

	private Measurement measure(MonitoredQuery query, Kind kind, String schema, String sql) {
		return measurements.save(new Measurement(query.getId(), kind, measurer.measure(sandboxDatabase, schema, sql)));
	}

	@PreDestroy
	void shutdown() {
		worker.shutdownNow();
	}

}
