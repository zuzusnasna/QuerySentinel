package com.querysentinel.sandbox;

import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.sandbox.Verification.Status;
import java.time.LocalDateTime;

public record VerificationResponse(long id, long suggestionId, Status status, MeasurementResponse before,
		MeasurementResponse after, Double timeImprovementPct, Double rowsImprovementPct, Boolean resultEquivalent,
		String message, LocalDateTime createdAt, LocalDateTime finishedAt) {
}
