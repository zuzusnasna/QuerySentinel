package com.querysentinel.judge;

import java.util.List;

/** 파라미터 한 세트의 점검 결과. 실행하지 못했으면 current 값이, 행 수를 비교할 수 없으면 두 행 수가 null이다. */
public record VariantResult(int variant, List<Object> params, Status status, boolean planChanged, double baselineMs,
		Double currentMs, Long baselineRows, Long currentRows) {

	/** 실행 계획과 조회 행 수가 기준과 같은데 시간만 달라진 정도. 비교할 수 없으면 null */
	Double pureTimeRatio() {
		return currentMs == null || planChanged || baselineRows == null || currentRows > baselineRows ? null
				: currentMs / Math.max(baselineMs, 0.001);
	}

}
