package com.querysentinel.experiment;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.experiment.Experiment.Kind;
import com.querysentinel.team.TeamId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/experiments")
class ExperimentController {

	private final ExperimentService service;

	ExperimentController(ExperimentService service) {
		this.service = service;
	}

	@PostMapping("/ddl")
	@ResponseStatus(HttpStatus.ACCEPTED)
	Experiment ddl(@TeamId long teamId, @Valid @RequestBody DdlRequest request) {
		AuditLog.note(request.ddl());
		return service.tryDdl(teamId, request.ddl());
	}

	@PostMapping("/growth")
	@ResponseStatus(HttpStatus.ACCEPTED)
	Experiment growth(@TeamId long teamId, @Valid @RequestBody GrowthRequest request) {
		AuditLog.note(request.factor() + "배");
		return service.tryGrowth(teamId, request.factor());
	}

	/** 최근 10개를 새것부터 준다. */
	@GetMapping
	List<Experiment> recent(@TeamId long teamId, @RequestParam Kind kind) {
		return service.recent(teamId, kind);
	}

	@GetMapping("/{id}")
	Experiment get(@TeamId long teamId, @PathVariable long id) {
		return service.get(teamId, id);
	}

	record DdlRequest(@NotBlank String ddl) {
	}

	record GrowthRequest(@Min(2) @Max(10) int factor) {
	}

}
