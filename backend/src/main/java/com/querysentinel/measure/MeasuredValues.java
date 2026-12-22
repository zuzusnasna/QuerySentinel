package com.querysentinel.measure;

import java.util.List;

public record MeasuredValues(double execTimeMs, long rowsExamined, long rowsReturned, List<PlanRow> plan,
		String analyzeTree, List<IndexInfo> indexes, int sampleCount) {
}
