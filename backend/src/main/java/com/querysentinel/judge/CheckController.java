package com.querysentinel.judge;

import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.team.TeamId;
import java.time.Duration;
import java.util.List;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class CheckController {

	private final CheckService service;

	CheckController(CheckService service) {
		this.service = service;
	}

	@PostMapping("/queries/{id}/baseline")
	MeasurementResponse baseline(@TeamId long teamId, @PathVariable long id) {
		return MeasurementResponse.from(service.measureBaseline(teamId, id));
	}

	@PostMapping("/queries/{id}/check")
	CheckResponse check(@TeamId long teamId, @PathVariable long id) {
		return CheckResponse.from(service.check(teamId, id));
	}

	@PostMapping("/checks/run")
	List<CheckResponse> checkAll(@TeamId long teamId) {
		return service.checkAll(teamId, Duration.ZERO).stream().map(CheckResponse::from).toList();
	}

}
