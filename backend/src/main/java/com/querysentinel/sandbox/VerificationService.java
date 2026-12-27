package com.querysentinel.sandbox;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionGuard;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.AppInstance;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.RegressionJudge;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.sandbox.Verification.Status;
import com.querysentinel.team.TeamDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 수정안을 임시 스키마에 적용해 전후를 잰다. */
@Service
public class VerificationService {

	private static final int MAX_IMPACT_QUERIES = 10;

	/** 한 번에 하나씩 돌므로, 더 받으면 언제 끝날지 알 수 없다. */
	private static final int MAX_WAITING = 20;

	/** 수정안 하나의 검증이 끝났다. */
	record Finished(long teamId, long queryId) {
	}

	private final ApplicationEventPublisher events;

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

	private final ImpactProbe impactProbe;

	private final RowMultiplier rows;

	private final RegressionJudge judge;

	private final int timeoutSeconds;

	VerificationService(SuggestionService suggestions, QueryService queries, SuggestionGuard guard,
			VerificationRepository verifications, MeasurementRepository measurements, QueryMeasurer measurer,
			ClusterLock locks, AppInstance instance,
			SandboxRunner runner, SandboxSchema sandbox, ImpactProbe impactProbe,
			RowMultiplier rows, RegressionJudge judge, QsProperties properties, ApplicationEventPublisher events) {
		this.events = events;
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

	public Verification request(long teamId, long suggestionId) {
		Suggestion suggestion = suggestions.get(teamId, suggestionId);
		MonitoredQuery query = queries.get(teamId, suggestion.getQueryId());
		if (suggestion.getType() == Suggestion.Type.CACHE) {
			throw ApiException.conflict("캐싱 수정안은 샌드박스에서 검증할 수 없습니다.");
		}
		// 저장된 판정을 믿지 않고 실행 직전에 다시 검사한다
		String rejected = guard.check(query.sql(suggestion.getVariant()), suggestion.getDdl(), suggestion.getRewrittenSql());
		if (rejected != null) {
			throw ApiException.conflict("안전장치가 차단한 수정안입니다: " + rejected);
		}
		try (ClusterLock.Held turn = locks.tryAcquire(ClusterLock.Name.REQUEST, ClusterLock.GLOBAL, Duration.ofSeconds(5))) {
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
		if (verifications.countOfTeam(query.getTeamId(), Status.IN_PROGRESS) >= MAX_WAITING) {
			throw ApiException.tooManyRequests("기다리는 검증이 " + MAX_WAITING + "개입니다. 끝난 뒤 다시 실행하세요.");
		}
		Verification verification = verifications.save(new Verification(suggestionId, instance.id()));
		runner.submit(() -> run(verification.getId(), suggestion, query));
		return verification;
	}

	Optional<Verification> latest(long suggestionId) {
		return verifications.findFirstBySuggestionIdOrderByIdDesc(suggestionId);
	}

	public Verification get(long teamId, long id) {
		Verification verification = verifications.findById(id).orElseThrow(() -> notFound(id));
		try {
			suggestions.get(teamId, verification.getSuggestionId());
			return verification;
		}
		catch (ApiException otherTeam) {
			throw notFound(id);
		}
	}

	private static ApiException notFound(long id) {
		return ApiException.notFound("검증을 찾을 수 없습니다: " + id);
	}

	private void run(long id, Suggestion suggestion, MonitoredQuery query) {
		Verification verification = verifications.findById(id).orElseThrow();
		runner.run(query.getTeamId(), String.valueOf(id), () -> {
			verification.start();
			verifications.save(verification);
		}, database -> verify(database, verification, suggestion, query))
			.ifPresent(failure -> verification.finish(failure.skipped() ? Status.SKIPPED : Status.FAILED,
					failure.message()));
		verifications.save(verification);
		events.publishEvent(new Finished(query.getTeamId(), query.getId()));
	}

	private void verify(TeamDatabase database, Verification verification, Suggestion suggestion, MonitoredQuery query) throws SQLException {
		String original = query.sql(suggestion.getVariant());
		String fixed = suggestion.getRewrittenSql() == null ? original : suggestion.getRewrittenSql();
		Set<String> tables = SelectParser.parse(original).tables();

		String schema = sandbox.create(database, String.valueOf(verification.getId()), tables);
		Measurement before = measure(database, suggestion, Kind.SANDBOX_BEFORE, schema, original);
		if (suggestion.getDdl() != null) {
			applyIndex(database, verification, schema, suggestion.getDdl(), query, tables);
		}
		Measurement after = measure(database, suggestion, Kind.SANDBOX_AFTER, schema, fixed);

		String mismatch = suggestion.getRewrittenSql() == null ? null : mismatch(database, schema, tables, original, suggestion);
		verification.complete(before, after, suggestion.getRewrittenSql() == null ? null : mismatch == null, mismatch);
	}

	/** 재작성한 쿼리를 쓰면 안 되는 이유. 같은 결과를 내면 null */
	private String mismatch(TeamDatabase database, String schema, Set<String> tables, String original, Suggestion suggestion)
			throws SQLException {
		String fixed = suggestion.getRewrittenSql();
		ResultFingerprint expected = ResultFingerprint.of(database.sandbox(), schema, original, timeoutSeconds);
		ResultFingerprint actual = ResultFingerprint.of(database.sandbox(), schema, fixed, timeoutSeconds);
		if (!expected.hasSameRows(actual)) {
			return "재작성한 쿼리의 결과가 원래 쿼리와 다릅니다. 적용하면 안 됩니다.";
		}
		if (expected.orderHash() != actual.orderHash() && RewriteCheck.changesOrder(original, fixed)) {
			return "재작성한 쿼리의 행 순서가 원래 쿼리와 다릅니다. 적용하면 안 됩니다.";
		}
		RewriteCheck.Result edges;
		try (Connection connection = database.sandbox().open(schema)) {
			edges = RewriteCheck.compare(connection, schema, tables, original, fixed, timeoutSeconds);
		}
		if (edges == RewriteCheck.Result.DIFFERENT) {
			return "지금 데이터에서는 결과가 같지만, 조건의 경계값이나 NULL이 있으면 원래 쿼리와 달라집니다. 적용하면 안 됩니다.";
		}
		// 규칙의 재작성은 뜻이 같다고 정해 둔 것만 한다. LLM의 재작성은 비교할 행이 없으면 믿을 근거가 없다
		return edges == RewriteCheck.Result.UNKNOWN && expected.rows() == 0 && suggestion.isFromLlm()
				? "결과가 비어 있어 원래 쿼리와 같은지 확인하지 못했습니다." : null;
	}

	/** 인덱스를 더하면서, 같은 테이블만 쓰는 다른 감시 쿼리의 전후와 인덱스 크기, 쓰기 시간도 잰다. */
	private void applyIndex(TeamDatabase database, Verification verification, String schema, String ddl, MonitoredQuery query,
			Set<String> tables) throws SQLException {
		List<MonitoredQuery> others = queries.findAll(query.getTeamId())
			.stream()
			.filter(other -> !other.getId().equals(query.getId()))
			.filter(other -> tables.containsAll(ImpactProbe.tables(other)))
			.limit(MAX_IMPACT_QUERIES)
			.toList();
		List<String> indexed = guard.indexedTables(ddl);
		List<ImpactProbe.Before> before = impactProbe.measure(database, others, schema);
		Double writeBefore = insertMs(database, schema, indexed);
		long sizeBefore = sandbox.indexBytes(database, schema);

		sandbox.applyDdl(database, schema, ddl, tables);

		verification.recordIndexCost(
				impactProbe.compare(database, before, schema, (was, now) -> ImpactProbe.ignoringNoise(judge.judge(was, now))),
				sandbox.indexBytes(database, schema) - sizeBefore, writeBefore, insertMs(database, schema, indexed));
	}

	/** 인덱스를 만드는 테이블마다 1,000행을 넣는 시간의 합. 하나라도 못 재면 null */
	private Double insertMs(TeamDatabase database, String schema, List<String> tables) throws SQLException {
		double total = 0;
		for (String table : tables) {
			Double each = rows.insertMs(database, schema, table);
			if (each == null) {
				return null;
			}
			total += each;
		}
		return total;
	}

	private Measurement measure(TeamDatabase database, Suggestion suggestion, Kind kind, String schema, String sql) {
		return measurements.save(new Measurement(suggestion.getQueryId(), suggestion.getVariant(), kind,
				measurer.measure(database.sandbox(), schema, sql)));
	}

}
