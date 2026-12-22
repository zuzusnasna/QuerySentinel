package com.querysentinel.sandbox;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.measure.PlanRow;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 수정안과 그 검증 결과. 둘을 한 응답으로 보여주므로 검증 쪽 패키지에 둔다. */
@RestController
@RequestMapping("/api")
class SuggestionController {

	private final SuggestionService suggestions;

	private final VerificationService verificationService;

	private final VerificationRepository verifications;

	private final MeasurementRepository measurements;

	SuggestionController(SuggestionService suggestions, VerificationService verificationService,
			VerificationRepository verifications, MeasurementRepository measurements) {
		this.suggestions = suggestions;
		this.verificationService = verificationService;
		this.verifications = verifications;
		this.measurements = measurements;
	}

	@PostMapping("/queries/{id}/suggestions")
	List<SuggestionResponse> generate(@PathVariable long id) {
		return suggestions.generate(id).stream().map(this::toResponse).toList();
	}

	@GetMapping("/queries/{id}/suggestions")
	List<SuggestionResponse> list(@PathVariable long id) {
		return suggestions.findActive(id).stream().map(this::toResponse).toList();
	}

	@PostMapping("/suggestions/{id}/verify")
	@ResponseStatus(HttpStatus.ACCEPTED)
	VerificationResponse verify(@PathVariable long id) {
		return toResponse(verificationService.request(id));
	}

	@GetMapping("/verifications/{id}")
	VerificationResponse verification(@PathVariable long id) {
		return toResponse(verificationService.get(id));
	}

	private SuggestionResponse toResponse(Suggestion s) {
		VerificationResponse verification = verifications.findFirstBySuggestionIdOrderByIdDesc(s.getId())
			.map(this::toResponse)
			.orElse(null);
		return new SuggestionResponse(s.getId(), s.getRuleCode(), s.getType(), s.getDdl(), s.getRewrittenSql(),
				s.getCacheGuide(), s.getRationale(), s.getExpectedImprovement(), s.getEvidence(), s.getGuardStatus(),
				s.getGuardReason(), s.getCreatedAt(), verification);
	}

	private VerificationResponse toResponse(Verification v) {
		return new VerificationResponse(v.getId(), v.getSuggestionId(), v.getStatus(), measurement(v.getBeforeId()),
				measurement(v.getAfterId()), v.getTimeImprovementPct(), v.getRowsImprovementPct(),
				v.getResultEquivalent(), v.getImpacts(), v.getIndexSizeBytes(), v.getMessage(), v.getCreatedAt(), v.getFinishedAt());
	}

	private MeasurementResponse measurement(Long id) {
		return id == null ? null : measurements.findById(id).map(MeasurementResponse::from).orElse(null);
	}

	record SuggestionResponse(long id, String ruleCode, Suggestion.Type type, String ddl, String rewrittenSql,
			String cacheGuide, String rationale, String expectedImprovement, List<PlanRow> evidence,
			Suggestion.GuardStatus guardStatus, String guardReason, LocalDateTime createdAt,
			VerificationResponse verification) {
	}

}
