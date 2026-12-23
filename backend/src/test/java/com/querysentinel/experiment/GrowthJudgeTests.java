package com.querysentinel.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.Status;
import com.querysentinel.judge.Verdict;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GrowthJudgeTests {

	private final GrowthJudge judge = new GrowthJudge(
			new QsProperties(null, null, null, null, null, new QsProperties.Growth(5_000_000, 100, 1000), null, null, null));

	@ParameterizedTest
	@CsvSource({ "1, 50, OK", "50, 500, WARN", "200, 2000, FAIL", "900, 1100, OK" })
	void judgesByTimeAfterGrowth(double before, double after, Status expected) {
		assertThat(judge.judge(10, measured(before, 1000, "ALL"), measured(after, 10_000, "ALL")).status())
			.isEqualTo(expected);
	}

	@Test
	void explainsCauseAndWhenItGetsTooSlow() {
		Verdict verdict = judge.judge(10, measured(50, 1000, "ALL"), measured(500, 10_000, "ALL"));
		assertThat(verdict.reasons()).anySatisfy(reason -> assertThat(reason).contains("orders", "처음부터 끝까지"))
			.anySatisfy(reason -> assertThat(reason).contains("약 20배", "1,000ms"));
	}

	@Test
	void saysReadsStayTheSame() {
		assertThat(judge.judge(10, measured(1, 10, "ref"), measured(1, 10, "ref")).reasons()).singleElement()
			.asString()
			.contains("거의 그대로");
	}

	@Test
	void doesNotClaimSteadyReadsWhenRowsAreUndercounted() {
		PlanRow row = new PlanRow("DERIVED", "orders", "ALL", null, null, 1000L, 100.0, null);
		Measurement derived = new Measurement(1L, Kind.CURRENT,
				new MeasuredValues(500, 10, 1, List.of(row), null, List.of(), 5));
		Verdict verdict = judge.judge(10, derived, derived);
		assertThat(verdict.rowsRatio()).isNull();
		assertThat(verdict.reasons()).singleElement().asString().contains("비교하지 않았습니다");
	}

	private static Measurement measured(double ms, long rows, String accessType) {
		PlanRow row = new PlanRow("SIMPLE", "orders", accessType, null, null, rows, 100.0, null);
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(ms, rows, 1, List.of(row), null, List.of(), 5));
	}

}
