package com.querysentinel.judge;

import com.querysentinel.measure.MeasurementResponse;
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
	MeasurementResponse baseline(@PathVariable long id) {
		return MeasurementResponse.from(service.measureBaseline(id));
	}

	@PostMapping("/queries/{id}/check")
	CheckResponse check(@PathVariable long id) {
		return CheckResponse.from(service.check(id));
	}

	@PostMapping("/checks/run")
	List<CheckResponse> checkAll() {
		return service.checkAll().stream().map(CheckResponse::from).toList();
	}

}
