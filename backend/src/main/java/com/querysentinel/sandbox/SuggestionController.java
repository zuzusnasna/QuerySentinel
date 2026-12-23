package com.querysentinel.sandbox;

import com.querysentinel.advisor.AppliedFixes;
import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import java.security.Principal;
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

	private final AppliedFixes appliedFixes;

	private final LlmFixService llmFixes;

	private final TeamDatabases databases;

	SuggestionController(SuggestionService suggestions, VerificationService verificationService,
			VerificationRepository verifications, MeasurementRepository measurements, AppliedFixes appliedFixes,
			LlmFixService llmFixes, TeamDatabases databases) {
		this.databases = databases;
		this.llmFixes = llmFixes;
		this.appliedFixes = appliedFixes;
		this.suggestions = suggestions;
		this.verificationService = verificationService;
		this.verifications = verifications;
		this.measurements = measurements;
	}

	@PostMapping("/queries/{id}/suggestions")
	List<SuggestionResponse> generate(@TeamId long teamId, @PathVariable long id) {
		List<Suggestion> fromRules = suggestions.generate(teamId, id);
		llmFixes.askIfNeeded(teamId, id, fromRules);
		return toResponses(teamId, fromRules);
	}

	/** 규칙이 고치지 못한 쿼리를 로컬 LLM에 물은 상태 */
	@GetMapping("/queries/{id}/llm")
	LlmFixService.State llm(@TeamId long teamId, @PathVariable long id) {
		return llmFixes.state(teamId, id);
	}

	@GetMapping("/queries/{id}/suggestions")
	List<SuggestionResponse> list(@TeamId long teamId, @PathVariable long id) {
		return toResponses(teamId, suggestions.findShown(teamId, id));
	}

	@PostMapping("/suggestions/{id}/verify")
	@ResponseStatus(HttpStatus.ACCEPTED)
	VerificationResponse verify(@TeamId long teamId, @PathVariable long id) {
		return toResponse(teamId, verificationService.request(teamId, id));
	}

	/** 사람이 적용했다고 알려 주면 대상 DB에서 다시 재서 실제 효과를 남긴다. */
	@PostMapping("/suggestions/{id}/applied")
	SuggestionResponse applied(@TeamId long teamId, @PathVariable long id, Principal login) {
		return toResponse(databases.engine(teamId), appliedFixes.record(teamId, id, login.getName()));
	}

	@GetMapping("/verifications/{id}")
	VerificationResponse verification(@TeamId long teamId, @PathVariable long id) {
		return toResponse(teamId, verificationService.get(teamId, id));
	}

	private List<SuggestionResponse> toResponses(long teamId, List<Suggestion> shown) {
		Engine engine = databases.engine(teamId);
		return shown.stream().map(each -> toResponse(engine, each)).toList();
	}

	private SuggestionResponse toResponse(Engine engine, Suggestion s) {
		VerificationResponse verification = verifications.findFirstBySuggestionIdOrderByIdDesc(s.getId())
			.map(latest -> toResponse(engine, s, latest))
			.orElse(null);
		return new SuggestionResponse(s.getId(), s.getRuleCode(), s.getType(), engine.showDdl(s.getDdl()), engine.write(s.getRewrittenSql()),
				s.getCacheGuide(), s.getRationale(), s.getExpectedImprovement(), s.getPredictedRows(), s.getEvidence(),
				s.getGuardStatus(), s.getGuardReason(), s.getCreatedAt(), verification, s.isSuperseded(),
				appliedFixes.find(s.getId()).orElse(null));
	}

	private VerificationResponse toResponse(long teamId, Verification verification) {
		return toResponse(databases.engine(teamId), suggestions.get(teamId, verification.getSuggestionId()), verification);
	}

	private VerificationResponse toResponse(Engine engine, Suggestion suggestion, Verification v) {
		Measurement before = measurement(v.getBeforeId());
		Measurement after = measurement(v.getAfterId());
		boolean measured = before != null && after != null;
		return new VerificationResponse(v.getId(), v.getSuggestionId(), v.getStatus(),
				measured ? MeasurementResponse.from(before) : null, measured ? MeasurementResponse.from(after) : null,
				v.getTimeImprovementPct(), v.getRowsImprovementPct(), v.getResultEquivalent(), v.getImpacts(),
				v.getIndexSizeBytes(), v.getWriteBeforeMs(), v.getWriteAfterMs(),
				measured ? VerificationReport.of(suggestion, v, before, after).in(engine) : null, v.getMessage(), v.getCreatedAt(),
				v.getFinishedAt());
	}

	private Measurement measurement(Long id) {
		return id == null ? null : measurements.findById(id).orElse(null);
	}

	record SuggestionResponse(long id, String ruleCode, Suggestion.Type type, String ddl, String rewrittenSql,
			String cacheGuide, String rationale, String expectedImprovement, Long predictedRows, List<PlanRow> evidence,
			Suggestion.GuardStatus guardStatus, String guardReason, LocalDateTime createdAt,
			VerificationResponse verification, boolean superseded, AppliedFixes.AppliedFix applied) {
	}

}
