package com.querysentinel.measure;

import java.time.LocalDateTime;
import java.util.List;

public record MeasurementResponse(long id, double execTimeMs, Double minTimeMs, Double maxTimeMs, long rowsExamined, boolean rowsPartial, long rowsReturned, List<PlanRow> plan,
		String analyzeTree, int sampleCount, LocalDateTime measuredAt) {

	public static MeasurementResponse from(Measurement m) {
		return new MeasurementResponse(m.getId(), m.getExecTimeMs(), m.getMinTimeMs(), m.getMaxTimeMs(), m.getRowsExamined(), m.isRowsPartial(), m.getRowsReturned(),
				m.getPlan(), m.getAnalyzeTree(), m.getSampleCount(), m.getMeasuredAt());
	}

}
