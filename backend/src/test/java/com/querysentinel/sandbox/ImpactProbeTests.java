package com.querysentinel.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.judge.Status;
import com.querysentinel.judge.Verdict;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ImpactProbeTests {

	@ParameterizedTest
	@CsvSource({ "false, 1.0, OK", "true, 1.0, WARN", "false, 2.0, WARN", "false, , OK",
			"true, , WARN" })
	void timeAloneIsNotBlamedOnTheChange(boolean planChanged, Double rowsRatio, Status expected) {
		Verdict verdict = new Verdict(Status.WARN, List.of(), 1.8, rowsRatio, planChanged);
		assertThat(ImpactProbe.ignoringNoise(verdict).status()).isEqualTo(expected);
	}

}
