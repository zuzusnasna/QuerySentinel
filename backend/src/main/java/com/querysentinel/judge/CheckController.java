package com.querysentinel.judge;

import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamId;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class CheckController {

	private final CheckService service;

	private final QueryService queries;

	CheckController(CheckService service, QueryService queries) {
		this.service = service;
		this.queries = queries;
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
		Map<Long, String> names = queries.findAll(teamId)
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, MonitoredQuery::getName));
		return service.checkAll(teamId, Duration.ZERO)
			.stream()
			.map(result -> CheckResponse.from(result, names.get(result.getQueryId())))
			.toList();
	}

}
