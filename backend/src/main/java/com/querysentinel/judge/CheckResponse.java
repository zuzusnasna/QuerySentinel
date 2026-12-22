package com.querysentinel.judge;

import java.time.LocalDateTime;
import java.util.List;

public record CheckResponse(long id, long queryId, Status status, List<String> reasons, Double timeRatio,
		Double rowsRatio, boolean planChanged, List<VariantResult> variants, LocalDateTime checkedAt) {

	public static CheckResponse from(CheckResult result) {
		return new CheckResponse(result.getId(), result.getQueryId(), result.getStatus(), result.getReasons(),
				result.getTimeRatio(), result.getRowsRatio(), result.isPlanChanged(), result.getVariants(), result.getCheckedAt());
	}

}
