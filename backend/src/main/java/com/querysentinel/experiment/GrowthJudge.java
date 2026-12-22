package com.querysentinel.experiment;

import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.Status;
import com.querysentinel.judge.Verdict;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** 데이터가 늘어난 뒤의 시간으로 판정한다. 몇 배로 늘었든 여전히 빠르면 문제가 아니기 때문이다. */
@Component
class GrowthJudge {

	/** 이보다 덜 늘었으면 데이터 증가와 무관하게 원래 느린 쿼리로 본다. */
	private static final double MIN_RATIO = 1.5;

	/** 이보다 짧은 시간은 오차가 커서 앞날을 어림하지 않는다. */
	private static final double WORTH_FORECASTING_MS = 10;

	private final QsProperties.Growth settings;

	GrowthJudge(QsProperties properties) {
		this.settings = properties.growth();
	}

	/** @param factor 데이터를 몇 배로 늘렸는지 */
	Verdict judge(int factor, Measurement before, Measurement after) {
		double timeRatio = after.getExecTimeMs() / Math.max(before.getExecTimeMs(), 0.001);
		Double rowsRatio = after.rowsRatioTo(before);
		Status status = timeRatio < MIN_RATIO || after.getExecTimeMs() < settings.warnMs() ? Status.OK
				: after.getExecTimeMs() < settings.failMs() ? Status.WARN : Status.FAIL;

		List<String> reasons = new ArrayList<>();
		reasons.add(scaling(factor, rowsRatio, after));
		if (timeRatio >= MIN_RATIO && after.getExecTimeMs() >= WORTH_FORECASTING_MS) {
			reasons.add(String.format(Locale.ROOT, "시간은 %.1f배가 됩니다(%.1f → %,.1fms).", timeRatio, before.getExecTimeMs(),
					after.getExecTimeMs()));
			reasons.add(whenTooSlow(factor, before.getExecTimeMs(), after.getExecTimeMs()));
		}
		return new Verdict(status, reasons, timeRatio, rowsRatio, false);
	}

	private static String scaling(int factor, Double rowsRatio, Measurement after) {
		if (rowsRatio == null) {
			return "MySQL이 임시 결과를 만들며 읽은 행을 세지 않아 조회 행 수는 비교하지 않았습니다. 시간으로만 판단했습니다.";
		}
		if (rowsRatio < 1.2) {
			return "데이터가 늘어도 읽는 행은 거의 그대로입니다. 필요한 행만 찾아 읽습니다.";
		}
		List<String> scanned = after.getPlan()
			.stream()
			.filter(row -> row.isFullTableScan() || "index".equals(row.accessType()))
			.map(PlanRow::table)
			.distinct()
			.toList();
		String cause = scanned.isEmpty() ? "조건에 맞는 행 자체가 늘어난 만큼 더 읽습니다."
				: String.join(", ", scanned) + " 테이블을 처음부터 끝까지 읽는 구조라 데이터가 느는 만큼 더 읽습니다.";
		return String.format(Locale.ROOT, "데이터가 %d배가 되면 읽는 행은 %.1f배가 됩니다. %s", factor, rowsRatio, cause);
	}

	/** 두 측정점을 직선으로 이어 실패 기준을 넘는 배수를 어림한다. */
	private String whenTooSlow(int factor, double before, double after) {
		if (after >= settings.failMs()) {
			return String.format(Locale.ROOT, "이 규모에서 이미 %,.0fms를 넘습니다.", settings.failMs());
		}
		double perFactor = (after - before) / (factor - 1);
		return String.format(Locale.ROOT, "같은 추세로 늘면 데이터가 약 %,.0f배일 때 %,.0fms를 넘습니다(직선으로 어림한 값).",
				1 + (settings.failMs() - before) / perFactor, settings.failMs());
	}

}
