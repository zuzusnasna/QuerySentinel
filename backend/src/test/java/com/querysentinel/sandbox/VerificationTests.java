package com.querysentinel.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.sandbox.Verification.Status;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VerificationTests {

	@ParameterizedTest
	@CsvSource({
			// 시간, 최소, 최대 (전 → 후), 행 수 (전 → 후), 후 계획의 select_type
			"104, 87, 120, 91, 76, 109, 1000, 1000, SIMPLE, NO_IMPROVEMENT", // 범위가 겹치는 12%는 오차다
			"100, 95, 110, 80, 75, 90, 1000, 1000, SIMPLE, VERIFIED", // 겹치지 않는다
			"100, 40, 110, 30, 25, 45, 1000, 1000, SIMPLE, VERIFIED", // 겹쳐도 차이가 크다
			"100, 90, 110, 100, 90, 110, 1000, 10, SIMPLE, VERIFIED", // 읽는 행이 줄었다
			"100, 90, 110, 106, 95, 115, 1000, 750, SIMPLE, NO_IMPROVEMENT", // 조금 덜 읽지만 더 느리다
			"100, 90, 110, 100, 90, 110, 1000, 10, DERIVED, NO_IMPROVEMENT" }) // 행 수를 믿을 수 없다
	void improvementMustBeMoreThanNoise(double before, double beforeMin, double beforeMax, double after, double afterMin,
			double afterMax, long beforeRows, long afterRows, String selectType, Status expected) {
		Verification verification = new Verification(1L, null);
		verification.complete(measured(before, beforeMin, beforeMax, beforeRows, "SIMPLE", null),
				measured(after, afterMin, afterMax, afterRows, selectType, "idx_new"), null, null);
		assertThat(verification.getStatus()).isEqualTo(expected);
	}

	@Test
	void unusedIndexIsNotImprovementEvenIfFaster() {
		Verification verification = new Verification(1L, null);
		verification.complete(measured(100, 95, 110, 1000, "SIMPLE", null), measured(40, 35, 45, 1000, "SIMPLE", null), null, null);
		assertThat(verification.getStatus()).isEqualTo(Status.NO_IMPROVEMENT);
	}

	@Test
	void minAndMaxReadFromIndexBeforePlanningAreImprovement() {
		PlanRow row = new PlanRow("SIMPLE", null, null, null, null, null, null, "Select tables optimized away");
		Verification verification = new Verification(1L, null);
		verification.complete(measured(100, 95, 110, 1000, "SIMPLE", null),
				new Measurement(1L, Kind.SANDBOX_AFTER, new MeasuredValues(1, 1, 1, 1, 1, List.of(row), null, List.of(), 5)), null, null);
		assertThat(verification.getStatus()).isEqualTo(Status.VERIFIED);
	}

	@ParameterizedTest
	@CsvSource({ "70, NO_IMPROVEMENT", "40, VERIFIED" })
	void rewriteWithSamePlanMustBeClearlyFaster(double after, Status expected) {
		Verification verification = new Verification(1L, null);
		verification.complete(measured(100, 95, 110, 1000, "SIMPLE", "idx"), measured(after, after, after, 1000, "SIMPLE", "idx"), true, null);
		assertThat(verification.getStatus()).isEqualTo(expected);
	}

	@ParameterizedTest
	@CsvSource({ "1000, SIMPLE, VERIFIED", "6000, SIMPLE, NO_IMPROVEMENT", "10, DERIVED, NO_IMPROVEMENT" })
	void rewriteSlightlyFasterMustNotReadMore(long rows, String selectType, Status expected) {
		Verification verification = new Verification(1L, "test");
		verification.complete(measured(100, 95, 110, 1000, "SIMPLE", null), measured(70, 68, 75, rows, selectType, "idx"), true, null);
		assertThat(verification.getStatus()).isEqualTo(expected);
	}

	@Test
	void rewriteWithDifferentResultFails() {
		Verification verification = new Verification(1L, null);
		verification.complete(measured(100, 95, 110, 1000, "SIMPLE", null), measured(1, 1, 1, 1, "SIMPLE", "idx"), false, "다릅니다");
		assertThat(verification.getStatus()).isEqualTo(Status.FAILED);
	}

	private static Measurement measured(double ms, double min, double max, long rows, String selectType, String key) {
		PlanRow row = new PlanRow(selectType, "orders", "ALL", null, key, rows, 100.0, null);
		return new Measurement(1L, Kind.SANDBOX_BEFORE,
				new MeasuredValues(ms, min, max, rows, 1, List.of(row), null, List.of(), 5));
	}

}
