package com.querysentinel.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.querysentinel.common.QsProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimeNoiseTests {

	private final QsProperties.Judge settings = new QsProperties.Judge(1.5, 3.0, 5, 100);

	@Test
	void widensToTheUsualSwing() {
		assertThat(warnRatio(1.0, 1.0, 1.6, 0.9, 1.0)).isEqualTo(1.76, within(0.001));
	}

	@Test
	void needsEnoughSamples() {
		assertThat(warnRatio(1.0, 1.0, 1.6, 0.9)).isEqualTo(1.5);
	}

	@Test
	void staysStrictWhenSlownessPersists() {
		assertThat(warnRatio(1.0, 1.0, 1.8, 1.8, 1.8)).isEqualTo(1.5);
	}

	@Test
	void neverExceedsFailRatioNorDropsBelowWarnRatio() {
		assertThat(warnRatio(1.0, 1.0, 1.0, 1.0, 9.0)).isEqualTo(3.0);
		assertThat(warnRatio(1.0, 1.0, 1.0, 1.0, 1.0)).isEqualTo(1.5);
	}

	private double warnRatio(Double... past) {
		return TimeNoise.warnRatio(List.of(past), settings);
	}

}
