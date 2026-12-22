package com.querysentinel.sandbox;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionGuard;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.AppInstance;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.judge.RegressionJudge;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.sandbox.Verification.Status;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 수정안을 임시 스키마에 적용해 전후를 잰다. */
@Service
public class VerificationService {

	private static final int MAX_IMPACT_QUERIES = 10;

	/** 한 번에 하나씩 돌므로, 더 받으면 언제 끝날지 알 수 없다. */
	private static final int MAX_WAITING = 20;

	private final SuggestionService suggestions;

	private final QueryService queries;

	private final SuggestionGuard guard;

	private final VerificationRepository verifications;

	private final MeasurementRepository measurements;

	private final QueryMeasurer measurer;

	private final ClusterLock locks;

	private final AppInstance instance;

	private final SandboxRunner runner;

	private final SandboxSchema sandbox;

	private final SqlDatabase sandboxDatabase;

	private final ImpactProbe impactProbe;

	private final RowMultiplier rows;

	private final RegressionJudge judge;

	private final int timeoutSeconds;

	VerificationService(SuggestionService suggestions, QueryService queries, SuggestionGuard guard,
			VerificationRepository verifications, MeasurementRepository measurements, QueryMeasurer measurer,
			ClusterLock locks, AppInstance instance,
			SandboxRunner runner, SandboxSchema sandbox, SqlDatabase sandboxDatabase, ImpactProbe impactProbe,
			RowMultiplier rows, RegressionJudge judge, QsProperties properties) {
		this.suggestions = suggestions;
		this.queries = queries;
		this.guard = guard;
		this.verifications = verifications;
		this.measurements = measurements;
		this.measurer = measurer;
		this.locks = locks;
		this.instance = instance;
		this.runner = runner;
		this.sandbox = sandbox;
		this.sandboxDatabase = sandboxDatabase;
		this.impactProbe = impactProbe;
		this.rows = rows;
		this.judge = judge;
		this.timeoutSeconds = properties.measure().timeoutSeconds();
	}

	/** 꺼진 서버가 맡았던 검증을 실패로 바꾼다. */
	@Scheduled(fixedDelay = 30_000)
	void recoverInterrupted() {
		Set<String> alive = instance.alive();
		for (Verification running : verifications.findByStatusInOrderById(Status.IN_PROGRESS)) {
			if (!alive.contains(running.getInstanceId())) {
				running.finish(Status.FAILED, "검증 중에 서버가 꺼졌습니다. 다시 실행하세요.");
				verifications.save(running);
			}
		}
	}

	public Verification request(long suggestionId) {
		Suggestion suggestion = suggestions.get(suggestionId);
		MonitoredQuery query = queries.get(suggestion.getQueryId());
		if (suggestion.getType() == Suggestion.Type.CACHE) {
			throw ApiException.conflict("캐싱 수정안은 샌드박스에서 검증할 수 없습니다.");
		}
		// 저장된 판정을 믿지 않고 실행 직전에 다시 검사한다
		String rejected = guard.check(query.sql(suggestion.getVariant()), suggestion.getDdl(), suggestion.getRewrittenSql());
		if (rejected != null) {
			throw ApiException.conflict("안전장치가 차단한 수정안입니다: " + rejected);
		}
		try (ClusterLock.Held turn = locks.tryAcquire(ClusterLock.Name.REQUEST, Duration.ofSeconds(5))) {
			if (turn == null) {
				throw ApiException.tooManyRequests("요청이 몰렸습니다. 잠시 뒤 다시 실행하세요.");
			}
			return accept(suggestion, query);
		}
	}

	private Verification accept(Suggestion suggestion, MonitoredQuery query) {
		long suggestionId = suggestion.getId();
		Verification latest = verifications.findFirstBySuggestionIdOrderByIdDesc(suggestionId).orElse(null);
		if (latest != null && Status.IN_PROGRESS.contains(latest.getStatus())) {
			return latest;
		}
		if (verifications.countByStatusIn(Status.IN_PROGRESS) >= MAX_WAITING) {
			throw ApiException.tooManyRequests("기다리는 검증이 " + MAX_WAITING + "개입니다. 끝난 뒤 다시 실행하세요.");
		}
		Verification verification = verifications.save(new Verification(suggestionId, instance.id()));
		runner.submit(() -> run(verification.getId(), suggestion, query));
		return verification;
	}

	public Verification get(long id) {
		return verifications.findById(id).orElseThrow(() -> ApiException.notFound("검증을 찾을 수 없습니다: " + id));
	}

	private void run(long id, Suggestion suggestion, MonitoredQuery query) {
		Verification verification = get(id);
		runner.run(String.valueOf(id), () -> {
			verification.start();
			verifications.save(verification);
		}, () -> verify(verification, suggestion, query))
			.ifPresent(failure -> verification.finish(failure.skipped() ? Status.SKIPPED : Status.FAILED,
					failure.message()));
		verifications.save(verification);
	}

	private void verify(Verification verification, Suggestion suggestion, MonitoredQuery query) throws SQLException {
		String original = query.sql(suggestion.getVariant());
		String fixed = suggestion.getRewrittenSql() == null ? original : suggestion.getRewrittenSql();
		Set<String> tables = SelectParser.parse(original).tables();

		String schema = sandbox.create(String.valueOf(verification.getId()), tables);
		Measurement before = measure(suggestion, Kind.SANDBOX_BEFORE, schema, original);
		if (suggestion.getDdl() != null) {
			applyIndex(verification, schema, suggestion.getDdl(), query, tables);
		}
		Measurement after = measure(suggestion, Kind.SANDBOX_AFTER, schema, fixed);

		Boolean equivalent = null;
		if (suggestion.getRewrittenSql() != null) {
			equivalent = ResultFingerprint.of(sandboxDatabase, schema, original, timeoutSeconds)
				.equals(ResultFingerprint.of(sandboxDatabase, schema, fixed, timeoutSeconds));
		}
		verification.complete(before, after, equivalent);
	}

	/** 인덱스를 더하면서, 같은 테이블만 쓰는 다른 감시 쿼리의 전후와 인덱스 크기, 쓰기 시간도 잰다. */
	private void applyIndex(Verification verification, String schema, String ddl, MonitoredQuery query,
			Set<String> tables) throws SQLException {
		List<MonitoredQuery> others = queries.findAll()
			.stream()
			.filter(other -> !other.getId().equals(query.getId()))
			.filter(other -> tables.containsAll(ImpactProbe.tables(other)))
			.limit(MAX_IMPACT_QUERIES)
			.toList();
		String indexed = guard.indexedTable(ddl);
		List<ImpactProbe.Before> before = impactProbe.measure(others, schema);
		Double writeBefore = rows.insertMs(schema, indexed);
		long sizeBefore = sandbox.indexBytes(schema);

		sandbox.applyDdl(schema, ddl, tables);

		verification.recordIndexCost(
				impactProbe.compare(before, schema, (was, now) -> ImpactProbe.ignoringNoise(judge.judge(was, now))),
				sandbox.indexBytes(schema) - sizeBefore, writeBefore, rows.insertMs(schema, indexed));
	}

	private Measurement measure(Suggestion suggestion, Kind kind, String schema, String sql) {
		return measurements.save(new Measurement(suggestion.getQueryId(), suggestion.getVariant(), kind,
				measurer.measure(sandboxDatabase, schema, sql)));
	}

}
