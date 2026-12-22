package com.querysentinel.judge;

import com.querysentinel.common.QsProperties;
import java.util.List;

/**
 * 쿼리마다 평소에 시간이 흔들리는 폭. 실행 계획과 행 수가 그대로였던 지난 점검의 시간 배율로 정한다.
 */
final class TimeNoise {

	private static final int MIN_SAMPLES = 5;

	private static final double MARGIN = 1.1;

	private TimeNoise() {
	}

	/**
	 * 이 배율부터 느려진 것으로 본다. 절반 넘게 느렸다면 오차가 아니라 느려진 채로 굳은 것이므로 폭을 넓히지 않는다.
	 */
	static double warnRatio(List<Double> pastRatios, QsProperties.Judge settings) {
		if (pastRatios.size() < MIN_SAMPLES) {
			return settings.warnRatio();
		}
		List<Double> sorted = pastRatios.stream().sorted().toList();
		if (sorted.get(sorted.size() / 2) >= settings.warnRatio()) {
			return settings.warnRatio();
		}
		return Math.clamp(sorted.getLast() * MARGIN, settings.warnRatio(), settings.failRatio());
	}

}
