package com.querysentinel.measure;

import java.util.List;

/** @param execTimeMs 중앙값. min과 max는 반복 측정이 흔들린 범위다 */
public record MeasuredValues(double execTimeMs, double minTimeMs, double maxTimeMs, long rowsExamined,
		long rowsReturned, List<PlanRow> plan, String analyzeTree, List<IndexInfo> indexes, int sampleCount) {

	public MeasuredValues(double execTimeMs, long rowsExamined, long rowsReturned, List<PlanRow> plan,
			String analyzeTree, List<IndexInfo> indexes, int sampleCount) {
		this(execTimeMs, execTimeMs, execTimeMs, rowsExamined, rowsReturned, plan, analyzeTree, indexes, sampleCount);
	}

}
