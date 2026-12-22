package com.querysentinel.dataset;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionRepository;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.sandbox.Verification;
import com.querysentinel.sandbox.Verification.Status;
import com.querysentinel.sandbox.VerificationRepository;
import com.querysentinel.team.TeamId;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** 끝까지 실측한 수정안을 한 줄에 하나씩 JSON으로 내보낸다. 효과가 없던 것도 반례로 포함한다. */
@RestController
class DatasetController {

	private static final List<Status> MEASURED = List.of(Status.VERIFIED, Status.NO_IMPROVEMENT);

	private final VerificationRepository verifications;

	private final SuggestionRepository suggestions;

	private final QueryService queries;

	private final MeasurementRepository measurements;

	private final JsonMapper jsonMapper;

	DatasetController(VerificationRepository verifications, SuggestionRepository suggestions, QueryService queries,
			MeasurementRepository measurements, JsonMapper jsonMapper) {
		this.verifications = verifications;
		this.suggestions = suggestions;
		this.queries = queries;
		this.measurements = measurements;
		this.jsonMapper = jsonMapper;
	}

	@GetMapping("/api/dataset/export")
	ResponseEntity<String> export(@TeamId long teamId) {
		String lines = verifications.findOfTeam(teamId, MEASURED)
			.stream()
			.map(verification -> toRow(teamId, verification))
			.map(row -> jsonMapper.writeValueAsString(row) + "\n")
			.collect(Collectors.joining());
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType("application/x-ndjson;charset=UTF-8"))
			.header(HttpHeaders.CONTENT_DISPOSITION,
					ContentDisposition.attachment().filename("querysentinel-dataset.jsonl").build().toString())
			.body(lines);
	}

	private Row toRow(long teamId, Verification verification) {
		Suggestion suggestion = suggestions.findOfTeam(verification.getSuggestionId(), teamId).orElseThrow();
		MonitoredQuery query = queries.getIncludingInactive(teamId, suggestion.getQueryId());
		return new Row(query.sql(suggestion.getVariant()), measurement(verification.getBeforeId()), suggestion.getType(),
				suggestion.getDdl(), suggestion.getRewrittenSql(), suggestion.getRationale(), verification.getStatus(),
				measurement(verification.getAfterId()), verification.getTimeImprovementPct(),
				verification.getRowsImprovementPct());
	}

	private MeasurementResponse measurement(Long id) {
		Measurement measurement = measurements.findById(id).orElseThrow();
		return MeasurementResponse.from(measurement);
	}

	record Row(String query, MeasurementResponse before, Suggestion.Type type, String ddl, String rewrittenSql,
			String rationale, Status result, MeasurementResponse after, Double timeImprovementPct,
			Double rowsImprovementPct) {
	}

}
