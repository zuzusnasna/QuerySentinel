package com.querysentinel.judge;

import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 기준 측정과 현재 측정을 비교해 정상/경고/실패를 정한다. */
@Component
public class RegressionJudge {

	private final QsProperties.Judge settings;

	RegressionJudge(QsProperties properties) {
		this.settings = properties.judge();
	}

	public Verdict judge(Measurement baseline, Measurement current) {
		return judge(baseline, current, List.of(), TimeLimits.NONE);
	}

	/** @param pastTimeRatios 실행 계획과 행 수가 그대로였던 지난 점검의 시간 배율 */
	Verdict judge(Measurement baseline, Measurement current, List<Double> pastTimeRatios, TimeLimits limits) {
		List<String> reasons = new ArrayList<>();
		Status status = Status.OK;
		boolean planChanged = planChanged(baseline.getPlan(), current.getPlan());

		for (String table : tablesDegradedToFullScan(baseline.getPlan(), current.getPlan())) {
			status = Status.FAIL;
			reasons.add(table + ": 인덱스를 쓰던 접근이 전체 테이블 스캔(ALL)으로 바뀌었습니다.");
		}

		Double rowsRatio = current.rowsRatioTo(baseline);
		double timeRatio = current.getExecTimeMs() / Math.max(baseline.getExecTimeMs(), 0.001);
		if (limits.isSet()) {
			Status byLimit = limits.judge(current.getExecTimeMs());
			if (byLimit != Status.OK) {
				status = worse(status, byLimit);
				reasons.add(String.format(Locale.ROOT, "실행 시간 %.1fms가 이 쿼리의 %s 기준 %.1fms를 넘었습니다.", current.getExecTimeMs(),
						byLimit == Status.FAIL ? "실패" : "경고", byLimit == Status.FAIL ? limits.failMs() : limits.warnMs()));
			}
		}
		else if (baseline.getExecTimeMs() >= settings.minBaselineMs()) {
			boolean sameWork = !planChanged && rowsRatio != null && rowsRatio <= 1;
			double warnRatio = sameWork ? TimeNoise.warnRatio(pastTimeRatios, settings) : settings.warnRatio();
			Status byTime = byRatio(timeRatio, warnRatio);
			if (byTime == Status.WARN && sameWork && overlaps(baseline, current)) {
				reasons.add(String.format(Locale.ROOT,
						"실행 시간은 %s배지만 실행 계획과 조회 행 수가 그대로이고 측정 범위가 기준과 겹쳐(기준 최대 %.1fms, 이번 최소 %.1fms) 정상으로 봅니다.",
						times(timeRatio), baseline.getMaxTimeMs(), current.getMinTimeMs()));
			}
			else if (byTime != Status.OK) {
				status = worse(status, byTime);
				reasons.add(String.format(Locale.ROOT, "실행 시간이 %s배로 늘었습니다 (%.1fms → %.1fms).", times(timeRatio),
						baseline.getExecTimeMs(), current.getExecTimeMs()));
			}
			else if (timeRatio >= settings.warnRatio()) {
				reasons.add(String.format(Locale.ROOT,
						"실행 시간은 %s배지만 이 쿼리의 평소 오차(%s배 미만) 안이고, 실행 계획과 조회 행 수가 그대로라 정상으로 봅니다.",
						times(timeRatio), times(warnRatio)));
			}
		}

		if (rowsRatio != null && current.getRowsExamined() >= settings.minRows()) {
			Status byRows = byRatio(rowsRatio, settings.warnRatio());
			if (byRows != Status.OK) {
				status = worse(status, byRows);
				reasons.add(String.format(Locale.ROOT, "조회 행 수가 %s배로 늘었습니다 (%,d행 → %,d행).", times(rowsRatio),
						baseline.getRowsExamined(), current.getRowsExamined()));
			}
		}

		return new Verdict(status, reasons, timeRatio, rowsRatio, planChanged);
	}

	/** 이번에 가장 빨랐던 실행이 기준에서 가장 느렸던 실행보다 느리지 않은지. 예전 기록에는 범위가 없다. */
	private static boolean overlaps(Measurement baseline, Measurement current) {
		return baseline.getMaxTimeMs() != null && current.getMinTimeMs() != null
				&& current.getMinTimeMs() <= baseline.getMaxTimeMs();
	}

	private Status byRatio(double ratio, double warnRatio) {
		if (ratio >= settings.failRatio()) {
			return Status.FAIL;
		}
		return ratio >= warnRatio ? Status.WARN : Status.OK;
	}

	private Status worse(Status a, Status b) {
		return a.compareTo(b) >= 0 ? a : b;
	}

	/** 기준에서는 전체 스캔이 없던 테이블(별칭)이 지금은 전체 스캔이면 악화로 본다. */
	private List<String> tablesDegradedToFullScan(List<PlanRow> baseline, List<PlanRow> current) {
		return current.stream()
			.filter(PlanRow::isFullTableScan)
			.map(PlanRow::table)
			.distinct()
			.filter(table -> baseline.stream().anyMatch(row -> table.equals(row.table()))
					&& baseline.stream().noneMatch(row -> table.equals(row.table()) && row.isFullTableScan()))
			.toList();
	}

	private boolean planChanged(List<PlanRow> baseline, List<PlanRow> current) {
		if (baseline.size() != current.size()) {
			return true;
		}
		for (int i = 0; i < baseline.size(); i++) {
			PlanRow before = baseline.get(i);
			PlanRow after = current.get(i);
			if (!Objects.equals(before.table(), after.table()) || !Objects.equals(before.accessType(), after.accessType())
					|| !Objects.equals(before.key(), after.key())) {
				return true;
			}
		}
		return false;
	}

	/** 10배부터는 소수점을 빼고 쓴다. */
	private static String times(double ratio) {
		return String.format(Locale.ROOT, ratio < 10 ? "%.1f" : "%,.0f", ratio);
	}

}
