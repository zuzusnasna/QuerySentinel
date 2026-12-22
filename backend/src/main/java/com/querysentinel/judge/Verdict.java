package com.querysentinel.judge;

import java.util.List;

/** 비율은 기준 대비 배율이다. 실행하지 못했거나 비교할 수 없으면 null */
public record Verdict(Status status, List<String> reasons, Double timeRatio, Double rowsRatio, boolean planChanged) {

	public static Verdict notExecutable(String cause) {
		return new Verdict(Status.FAIL, List.of("쿼리를 실행하지 못했습니다: " + cause), null, null, false);
	}

	/** 실행 계획이 그대로이고 읽는 행이 늘었다는 증거도 없는데 시간만 느려졌는지 */
	public boolean isSlowOnlyByTime() {
		return status != Status.OK && !planChanged && timeRatio != null && (rowsRatio == null || rowsRatio <= 1);
	}

}
