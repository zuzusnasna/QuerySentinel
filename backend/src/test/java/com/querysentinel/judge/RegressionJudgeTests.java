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
			new QsProperties(null, null, null, null, new QsProperties.Judge(1.5, 3.0, 5, 100), null, null));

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

	private Measurement measured(double ms, long rows, String accessType) {
		PlanRow row = new PlanRow("SIMPLE", "orders", accessType, null, null, rows, 100.0, null);
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(ms, rows, 1, List.of(row), null, List.of(), 5));
	}

}
