package com.querysentinel.dashboard;

import com.querysentinel.judge.CheckResponse;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckResultRepository;
import com.querysentinel.judge.Status;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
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

	DashboardController(QueryService queries, MeasurementRepository measurements, CheckResultRepository checks) {
		this.queries = queries;
		this.measurements = measurements;
		this.checks = checks;
	}

	@GetMapping("/dashboard/summary")
	Summary summary() {
		List<QueryStatus> statuses = queries.findAll().stream().map(this::toStatus).toList();
		return new Summary(count(statuses, State.OK), count(statuses, State.WARN), count(statuses, State.FAIL),
				count(statuses, State.NOT_CHECKED) + count(statuses, State.NO_BASELINE), statuses);
	}

	@GetMapping("/queries/{id}/comparison")
	Comparison comparison(@PathVariable long id) {
		queries.get(id);
		Measurement baseline = baseline(id);
		CheckResult check = latestCheck(id, baseline);
		Measurement current = check == null || check.getCurrentId() == null ? null
				: measurements.findById(check.getCurrentId()).orElse(null);
		List<IndexInfo> missing = baseline == null || current == null ? List.of()
				: baseline.getIndexes().stream().filter(index -> !current.getIndexes().contains(index)).toList();
		return new Comparison(baseline == null ? null : MeasurementResponse.from(baseline),
				current == null ? null : MeasurementResponse.from(current),
				check == null ? null : CheckResponse.from(check), missing);
	}

	/** 최근 점검 30회를 오래된 순서로 준다. 실행하지 못한 점검은 시간과 행 수가 null이다. */
	@GetMapping("/queries/{id}/history")
	List<HistoryPoint> history(@PathVariable long id) {
		queries.get(id);
		return recentChecks(id);
	}

	private List<HistoryPoint> recentChecks(long queryId) {
		List<CheckResult> recent = checks.findTop30ByQueryIdOrderByIdDesc(queryId).reversed();
		Map<Long, Measurement> byId = measurements
			.findAllById(recent.stream().map(CheckResult::getCurrentId).filter(Objects::nonNull).toList())
			.stream()
			.collect(Collectors.toMap(Measurement::getId, Function.identity()));
		return recent.stream().map(check -> {
			Measurement measured = check.getCurrentId() == null ? null : byId.get(check.getCurrentId());
			return new HistoryPoint(check.getStatus(), measured == null ? null : measured.getExecTimeMs(),
					measured == null ? null : measured.getRowsExamined(), check.getCheckedAt());
		}).toList();
	}

	private QueryStatus toStatus(MonitoredQuery query) {
		Measurement baseline = baseline(query.getId());
		CheckResult check = latestCheck(query.getId(), baseline);
		State state = baseline == null ? State.NO_BASELINE
				: check == null ? State.NOT_CHECKED : State.valueOf(check.getStatus().name());
		return new QueryStatus(query.getId(), query.getName(), state, check == null ? null : check.getTimeRatio(),
				check == null ? null : check.getRowsRatio(), check == null ? List.of() : check.getReasons(),
				check == null ? null : check.getCheckedAt(), baseline == null ? null : baseline.getExecTimeMs(),
				recentChecks(query.getId()));
	}

	private Measurement baseline(long queryId) {
		return measurements.findFirstByQueryIdAndKindOrderByIdDesc(queryId, Kind.BASELINE).orElse(null);
	}

	/** 기준을 다시 잰 뒤에는 옛 기준으로 낸 판정을 보여주지 않는다. */
	private CheckResult latestCheck(long queryId, Measurement baseline) {
		return checks.findFirstByQueryIdOrderByIdDesc(queryId)
			.filter(check -> baseline != null && check.getBaselineId().equals(baseline.getId()))
			.orElse(null);
	}

	private static long count(List<QueryStatus> statuses, State state) {
		return statuses.stream().filter(status -> status.state() == state).count();
	}

	enum State {

		OK, WARN, FAIL, NOT_CHECKED, NO_BASELINE

	}

	record Summary(long ok, long warn, long fail, long unchecked, List<QueryStatus> queries) {
	}

	record QueryStatus(long id, String name, State state, Double timeRatio, Double rowsRatio, List<String> reasons,
			LocalDateTime checkedAt, Double baselineMs, List<HistoryPoint> history) {
	}

	record HistoryPoint(Status status, Double execTimeMs, Long rowsExamined, LocalDateTime checkedAt) {
	}

	record Comparison(MeasurementResponse baseline, MeasurementResponse current, CheckResponse check,
			List<IndexInfo> missingIndexes) {
	}

}
