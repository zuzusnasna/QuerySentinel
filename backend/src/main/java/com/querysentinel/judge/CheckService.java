package com.querysentinel.judge;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamTurns;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;

@Service
public class CheckService {

	private static final Comparator<Measurement> SLOWEST = Comparator.comparingDouble(Measurement::getExecTimeMs);

	/** 판정이 같으면 기준이 더 느린 세트를 고른다. 점검할 때마다 대표가 바뀌지 않게 하기 위해서다. */
	private static final Comparator<Outcome> WORST = Comparator
		.comparing((Outcome outcome) -> outcome.verdict().status())
		.thenComparing(Outcome::baseline, SLOWEST);

	private final QueryService queries;

	private final QueryMeasurer measurer;

	private final RegressionJudge judge;

	private final MeasurementRepository measurements;

	private final CheckResultRepository checks;

	/** 화면에서 누른 점검이 차례를 기다리는 시간. 길면 요청이 쌓여 다른 화면까지 느려진다 */
	private static final Duration MAX_WAIT = Duration.ofSeconds(20);

	/** 측정이 겹치면 서로 느려져 회귀처럼 보이므로 같은 DB 서버에서는 한 번에 하나만 잰다. */
	private final TeamTurns turns;

	CheckService(QueryService queries, QueryMeasurer measurer, RegressionJudge judge,
			MeasurementRepository measurements, CheckResultRepository checks, TeamTurns turns) {
		this.turns = turns;
		this.queries = queries;
		this.measurer = measurer;
		this.judge = judge;
		this.measurements = measurements;
		this.checks = checks;
	}

	/** 모든 파라미터 세트를 재고 가장 느린 것을 돌려준다. 하나라도 실패하면 아무것도 저장하지 않는다. */
	public Measurement measureBaseline(long teamId, long queryId) {
		MonitoredQuery query = queries.get(teamId, queryId);
		try (TeamTurns.Turn turn = turn(teamId, MAX_WAIT)) {
			List<Measurement> measured = IntStream.range(0, query.variants().size())
				.mapToObj(variant -> measureOnce(turn.database(), query, variant, Kind.BASELINE))
				.toList();
			return measurements.saveAll(measured).stream().max(SLOWEST).orElseThrow();
		}
		catch (MeasurementFailedException e) {
			throw ApiException.conflict("기준을 측정하지 못했습니다: " + e.getMessage());
		}
	}

	public CheckResult check(long teamId, long queryId) {
		MonitoredQuery query = queries.get(teamId, queryId);
		List<Measurement> baselines = measurements.findLatest(Kind.BASELINE, List.of(queryId));
		if (baselines.isEmpty()) {
			throw ApiException.conflict("기준 측정이 없습니다. 먼저 기준을 측정하세요.");
		}
		try (TeamTurns.Turn turn = turn(teamId, MAX_WAIT)) {
			return check(turn.database(), query, baselines);
		}
	}

	/**
	 * 한 팀에서 기준이 있는 쿼리만 점검한다. 하나가 실행에 실패해도 나머지는 계속 점검한다.
	 * @param wait 다른 점검이 끝나기를 기다릴 시간
	 */
	public List<CheckResult> checkAll(long teamId, Duration wait) {
		// 잴 것이 없으면 DB가 없는 팀이어도 오류가 아니다
		if (baselines(teamId).isEmpty()) {
			return List.of();
		}
		try (TeamTurns.Turn turn = turn(teamId, wait)) {
			return checkEach(teamId, turn.database());
		}
	}

	private TeamTurns.Turn turn(long teamId, Duration wait) {
		TeamTurns.Turn turn = turns.tryAcquire(ClusterLock.Name.CHECK, teamId, wait);
		if (turn == null) {
			throw ApiException.conflict("다른 점검이 진행 중입니다. 끝난 뒤 다시 실행하세요.");
		}
		return turn;
	}

	private List<CheckResult> checkEach(long teamId, TeamDatabase database) {
		Map<Long, List<Measurement>> baselines = baselines(teamId);
		return queries.findAll(teamId)
			.stream()
			.filter(query -> baselines.containsKey(query.getId()))
			.map(query -> check(database, query, baselines.get(query.getId())))
			.toList();
	}

	/** 기준이 있는 쿼리의 번호 → 파라미터 세트별 기준 */
	private Map<Long, List<Measurement>> baselines(long teamId) {
		return measurements
			.findLatest(Kind.BASELINE, queries.findAll(teamId).stream().map(MonitoredQuery::getId).toList())
			.stream()
			.collect(Collectors.groupingBy(Measurement::getQueryId));
	}

	/** 파라미터 세트를 모두 점검하고 가장 나쁜 것으로 판정한다. */
	private CheckResult check(TeamDatabase database, MonitoredQuery query, List<Measurement> baselines) {
		List<CheckResult> past = checks.findTop30ByQueryIdOrderByIdDesc(query.getId());
		List<Outcome> outcomes = baselines.stream().map(baseline -> checkVariant(database, query, baseline, past)).toList();
		Outcome worst = outcomes.stream().max(WORST).orElseThrow();
		Long currentId = worst.current() == null ? null : measurements.save(worst.current()).getId();
		return checks.save(new CheckResult(query.getId(), worst.baseline().getId(), currentId,
				worst.baseline().getVariant(), worst.verdict(),
				outcomes.stream().map(outcome -> outcome.toResult(query)).toList()));
	}

	private Outcome checkVariant(TeamDatabase database, MonitoredQuery query, Measurement baseline,
			List<CheckResult> past) {
		int variant = baseline.getVariant();
		List<Double> pastRatios = past.stream()
			.filter(check -> !check.getCheckedAt().isBefore(baseline.getMeasuredAt()))
			.flatMap(check -> check.variantResult(variant).stream())
			.map(VariantResult::pureTimeRatio)
			.filter(Objects::nonNull)
			.toList();
		try {
			Measurement current = measureOnce(database, query, variant, Kind.CURRENT);
			Verdict verdict = judge.judge(baseline, current, pastRatios, TimeLimits.of(query));
			if (verdict.isSlowOnlyByTime()) {
				// 순간적인 부하를 회귀로 알리지 않도록 한 번 더 재고 빠른 쪽을 쓴다
				Measurement again = measureOnce(database, query, variant, Kind.CURRENT);
				if (again.getExecTimeMs() < current.getExecTimeMs()) {
					current = again;
					verdict = judge.judge(baseline, again, pastRatios, TimeLimits.of(query));
				}
			}
			return new Outcome(baseline, current, verdict);
		}
		catch (MeasurementFailedException e) {
			return new Outcome(baseline, null, Verdict.notExecutable(e.getMessage()));
		}
	}

	private Measurement measureOnce(TeamDatabase database, MonitoredQuery query, int variant, Kind kind) {
		return new Measurement(query.getId(), variant, kind,
				measurer.measure(database.target(), database.schema(), query.sql(variant)));
	}

	/** @param current 실행하지 못했으면 null */
	private record Outcome(Measurement baseline, Measurement current, Verdict verdict) {

		VariantResult toResult(MonitoredQuery query) {
			boolean comparable = current == null || current.rowsRatioTo(baseline) != null;
			return new VariantResult(baseline.getVariant(), query.variants().get(baseline.getVariant()).params(),
					verdict.status(), verdict.planChanged(), baseline.getExecTimeMs(),
					current == null ? null : current.getExecTimeMs(), comparable ? baseline.getRowsExamined() : null,
					current == null || !comparable ? null : current.getRowsExamined());
		}

	}

}
