package com.querysentinel.dashboard;

import com.querysentinel.advisor.AppliedFixes;
import com.querysentinel.judge.CheckResponse;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckResultRepository;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.measure.PlanExplainer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.schedule.AlertMutes;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 화면에 필요한 읽기 전용 조합. */
@RestController
@RequestMapping("/api")
class DashboardController {

	private final QueryService queries;

	private final MeasurementRepository measurements;

	private final CheckResultRepository checks;

	private final HistoryReader histories;

	private final AlertMutes mutes;

	private final AppliedFixes fixes;

	private final TeamDatabases databases;

	DashboardController(QueryService queries, MeasurementRepository measurements, CheckResultRepository checks,
			HistoryReader histories, AlertMutes mutes, AppliedFixes fixes, TeamDatabases databases) {
		this.databases = databases;
		this.fixes = fixes;
		this.mutes = mutes;
		this.queries = queries;
		this.measurements = measurements;
		this.checks = checks;
		this.histories = histories;
	}

	@GetMapping("/dashboard/summary")
	Summary summary(@TeamId long teamId) {
		List<MonitoredQuery> all = queries.findAll(teamId);
		List<Long> ids = all.stream().map(MonitoredQuery::getId).toList();
		Map<Long, List<Measurement>> baselines = measurements.findLatest(Kind.BASELINE, ids)
			.stream()
			.collect(Collectors.groupingBy(Measurement::getQueryId));
		Map<Long, CheckResult> latest = checks.findLatest(ids)
			.stream()
			.collect(Collectors.toMap(CheckResult::getQueryId, Function.identity()));
		Map<Long, List<HistoryPoint>> history = histories.recent(ids);

		Map<Long, AlertMutes.Mute> muted = mutes.ofTeam(teamId);
		List<QueryStatus> statuses = all.stream()
			.map(query -> QueryStatus.of(query,
					Judged.of(baselines.getOrDefault(query.getId(), List.of()), latest.get(query.getId())),
					history.getOrDefault(query.getId(), List.of()), muted.get(query.getId())))
			.toList();
		return new Summary(count(statuses, State.OK), count(statuses, State.WARN), count(statuses, State.FAIL),
				count(statuses, State.NOT_CHECKED) + count(statuses, State.NO_BASELINE), statuses, fixes.recent(teamId));
	}

	@GetMapping("/queries/{id}/comparison")
	Comparison comparison(@TeamId long teamId, @PathVariable long id) {
		Judged judged = judged(teamId, id);
		Measurement baseline = judged.baseline();
		CheckResult check = judged.check();
		Measurement current = check == null || check.getCurrentId() == null ? null
				: measurements.findById(check.getCurrentId()).orElse(null);
		List<IndexInfo> missing = baseline == null || current == null ? List.of()
				: baseline.getIndexes().stream().filter(index -> !current.getIndexes().contains(index)).toList();
		return new Comparison(databases.engine(teamId).write(queries.get(teamId, id).sql(baseline == null ? 0 : baseline.getVariant())), baseline == null ? null : MeasurementResponse.from(baseline),
				current == null ? null : MeasurementResponse.from(current),
				check == null ? null : CheckResponse.from(check), missing,
				current == null ? List.of() : PlanExplainer.explain(baseline.getPlan(), current.getPlan()),
				mutes.ofTeam(teamId).get(id));
	}

	/** 최근 점검 30회를 오래된 순서로 준다. 비교 화면이 보여주는 파라미터 세트의 값만 이어 준다. */
	@GetMapping("/queries/{id}/history")
	List<HistoryPoint> history(@TeamId long teamId, @PathVariable long id) {
		Judged judged = judged(teamId, id);
		int variant = judged.baseline() == null ? 0 : judged.baseline().getVariant();
		List<HistoryPoint> headline = histories.recent(List.of(id)).getOrDefault(id, List.of());
		List<CheckResult> recent = checks.findTop30ByQueryIdOrderByIdDesc(id).reversed();
		return IntStream.range(0, recent.size())
			.mapToObj(i -> recent.get(i)
				.variantResult(variant)
				.map(result -> new HistoryPoint(result.status(), result.currentMs(), result.currentRows(),
						recent.get(i).getCheckedAt()))
				.orElseGet(() -> headline.get(i)))
			.toList();
	}

	private Judged judged(long teamId, long queryId) {
		queries.get(teamId, queryId);
		return Judged.of(measurements.findLatest(Kind.BASELINE, List.of(queryId)),
				checks.findFirstByQueryIdOrderByIdDesc(queryId).orElse(null));
	}

	/** 화면이 대표로 보여줄 기준과, 그 기준으로 낸 판정. 없으면 각각 null */
	private record Judged(Measurement baseline, CheckResult check) {

		/** 기준을 다시 잰 뒤에는 옛 기준으로 낸 판정을 보여주지 않는다. */
		static Judged of(List<Measurement> baselines, CheckResult latest) {
			return baselines.stream()
				.filter(baseline -> latest != null && baseline.getId().equals(latest.getBaselineId()))
				.findFirst()
				.map(baseline -> new Judged(baseline, latest))
				.orElseGet(() -> new Judged(
						baselines.stream().max(Comparator.comparingDouble(Measurement::getExecTimeMs)).orElse(null), null));
		}

		State state() {
			return baseline == null ? State.NO_BASELINE
					: check == null ? State.NOT_CHECKED : State.valueOf(check.getStatus().name());
		}

	}

	private static long count(List<QueryStatus> statuses, State state) {
		return statuses.stream().filter(status -> status.state() == state).count();
	}

	enum State {

		OK, WARN, FAIL, NOT_CHECKED, NO_BASELINE

	}

	record Summary(long ok, long warn, long fail, long unchecked, List<QueryStatus> queries,
			List<AppliedFixes.RecentFix> fixes) {
	}

	record QueryStatus(long id, String name, State state, Double timeRatio, Double rowsRatio, List<String> reasons,
			LocalDateTime checkedAt, Double baselineMs, List<HistoryPoint> history, String owner, AlertMutes.Mute mute) {

		private static QueryStatus of(MonitoredQuery query, Judged judged, List<HistoryPoint> history,
				AlertMutes.Mute mute) {
			Double baselineMs = judged.baseline() == null ? null : judged.baseline().getExecTimeMs();
			CheckResult check = judged.check();
			return check == null
					? new QueryStatus(query.getId(), query.getName(), judged.state(), null, null, List.of(), null,
							baselineMs, history, query.getOwner(), mute)
					: new QueryStatus(query.getId(), query.getName(), judged.state(), check.getTimeRatio(),
							check.getRowsRatio(), check.getReasons(), check.getCheckedAt(), baselineMs, history, query.getOwner(), mute);
		}

	}

	/** @param sql 비교에 쓴 파라미터를 채운 쿼리 */
	record Comparison(String sql, MeasurementResponse baseline, MeasurementResponse current, CheckResponse check,
			List<IndexInfo> missingIndexes, List<String> planChanges, AlertMutes.Mute mute) {
	}

}
