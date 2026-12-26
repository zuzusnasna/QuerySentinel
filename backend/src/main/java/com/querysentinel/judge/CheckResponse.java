package com.querysentinel.judge;

import java.time.LocalDateTime;
import java.util.List;

public record CheckResponse(long id, long queryId, String queryName, Status status, List<String> reasons, Double timeRatio,
		Double rowsRatio, boolean planChanged, List<VariantResult> variants, LocalDateTime checkedAt) {

	/** 파라미터 세트별 결과에는 쿼리에 넣은 값이 있다. */
	CheckResponse withoutVariants() {
		return new CheckResponse(id, queryId, queryName, status, reasons, timeRatio, rowsRatio, planChanged, List.of(),
				checkedAt);
	}

	public static CheckResponse from(CheckResult result) {
		return from(result, null);
	}

	/** @param queryName 화면처럼 이름을 이미 아는 곳은 null */
	static CheckResponse from(CheckResult result, String queryName) {
		return new CheckResponse(result.getId(), result.getQueryId(), queryName, result.getStatus(), result.getReasons(),
				result.getTimeRatio(), result.getRowsRatio(), result.isPlanChanged(), result.getVariants(), result.getCheckedAt());
	}

}
