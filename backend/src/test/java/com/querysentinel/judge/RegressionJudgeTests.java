package com.querysentinel.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RegressionJudgeTests {

	private final RegressionJudge judge = new RegressionJudge(
			new QsProperties(null, null, null, null, new QsProperties.Judge(1.5, 3.0, 5, 100), null, null, null, null));

	@ParameterizedTest
	@CsvSource({ "10, 14.9, OK", "10, 15, WARN", "10, 29.9, WARN", "10, 30, FAIL", "10, 1, OK", "4.9, 100, OK",
			"5, 15, FAIL" })
	void judgesByTimeRatio(double before, double after, Status expected) {
		assertThat(judge.judge(measured(before, 10, "ref"), measured(after, 10, "ref")).status()).isEqualTo(expected);
	}

	@ParameterizedTest
	@CsvSource({ "1000, 1499, OK", "1000, 1500, WARN", "1000, 3000, FAIL", "1, 99, OK", "0, 100, FAIL" })
	void judgesByRowsRatio(long before, long after, Status expected) {
		assertThat(judge.judge(measured(1, before, "ref"), measured(1, after, "ref")).status()).isEqualTo(expected);
	}

	/** 정한 시간이 있으면 배율로 보지 않지만, 행 수와 전체 스캔은 그대로 본다. */
	@ParameterizedTest
	@CsvSource({ "10, 100, 200, , OK", "10, 201, 200, , WARN", "10, 301, 200, 300, FAIL", "1, 301, , 300, FAIL",
			"10, 300, , 300, OK" })
	void ownTimeLimitsReplaceTheTimeRatio(double before, double after, Double warnMs, Double failMs, Status expected) {
		TimeLimits limits = new TimeLimits(warnMs, failMs);
		assertThat(judge.judge(measured(before, 10, "ref"), measured(after, 10, "ref"), List.of(), limits).status())
			.isEqualTo(expected);
		assertThat(judge.judge(measured(1, 1000, "ref"), measured(1, 3000, "ref"), List.of(), limits).status())
			.isEqualTo(Status.FAIL);
	}

	@Test
	void fullScanDegradationFailsEvenWhenFast() {
		Verdict verdict = judge.judge(measured(1, 10, "ref"), measured(1, 10, "ALL"));
		assertThat(verdict.status()).isEqualTo(Status.FAIL);
		assertThat(verdict.planChanged()).isTrue();
		assertThat(verdict.reasons()).singleElement().asString().contains("orders", "ALL");
	}

	@Test
	void fullScanThatWasAlreadyThereIsNotRegression() {
		Verdict verdict = judge.judge(measured(10, 1000, "ALL"), measured(10, 1000, "ALL"));
		assertThat(verdict.status()).isEqualTo(Status.OK);
		assertThat(verdict.planChanged()).isFalse();
	}

	@ParameterizedTest
	@CsvSource({ "44.8, 80, 10, OK", // 가장 빠른 실행이 기준 범위 안이다
			"61, 80, 10, WARN", // 모든 실행이 기준보다 느리다
			"44.8, 160, 10, FAIL", // 3배는 범위와 관계없이 실패다
			"44.8, 80, 11, WARN" }) // 읽는 행이 늘었으면 오차가 아니다
	void overlappingRangesWithSameWorkAreNoise(double min, double median, long rows, Status expected) {
		PlanRow row = new PlanRow("SIMPLE", "orders", "ref", null, null, 10L, 100.0, null);
		Measurement baseline = new Measurement(1L, Kind.BASELINE,
				new MeasuredValues(52, 48, 60, 10, 1, List.of(row), null, List.of(), 5));
		Measurement current = new Measurement(1L, Kind.CURRENT,
				new MeasuredValues(median, min, median + 1, rows, 1, List.of(row), null, List.of(), 5));
		assertThat(judge.judge(baseline, current).status()).isEqualTo(expected);
	}

	@Test
	void undercountedRowsOfDerivedTablesAreNotCompared() {
		Measurement derived = derived(10, 2000);
		Verdict sameTime = judge.judge(measured(10, 400_000, "ref"), derived);
		assertThat(sameTime.rowsRatio()).isNull();
		assertThat(judge.judge(derived, measured(10, 400_000, "ref")).status()).isEqualTo(Status.OK);

		// 읽은 행이 그대로인지 알 수 없으므로 평소 오차라며 넘기지 않는다
		List<Double> noisy = List.of(1.0, 1.1, 1.2, 1.3, 2.0);
		assertThat(judge.judge(derived, derived(18, 2000), noisy, TimeLimits.NONE).status()).isEqualTo(Status.WARN);
		assertThat(judge.judge(measured(10, 10, "ref"), measured(18, 10, "ref"), noisy, TimeLimits.NONE).status()).isEqualTo(Status.OK);
	}

	private Measurement derived(double ms, long rows) {
		PlanRow row = new PlanRow("DERIVED", "orders", "ref", null, null, rows, 100.0, null);
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(ms, rows, 1, List.of(row), null, List.of(), 5));
	}

	private Measurement measured(double ms, long rows, String accessType) {
		PlanRow row = new PlanRow("SIMPLE", "orders", accessType, null, null, rows, 100.0, null);
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(ms, rows, 1, List.of(row), null, List.of(), 5));
	}

}
