package com.querysentinel.sandbox;

import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.sandbox.Verification.Status;
import java.time.LocalDateTime;
import java.util.List;

public record VerificationResponse(long id, long suggestionId, Status status, MeasurementResponse before,
		MeasurementResponse after, Double timeImprovementPct, Double rowsImprovementPct, Boolean resultEquivalent,
		List<QueryImpact> impacts, Long indexSizeBytes, Double writeBeforeMs, Double writeAfterMs, VerificationReport report, String message,
		LocalDateTime createdAt, LocalDateTime finishedAt) {
}
