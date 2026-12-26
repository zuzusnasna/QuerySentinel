package com.querysentinel.judge;

import com.querysentinel.measure.MeasurementResponse;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamId;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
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

	/**
	 * API 토큰(CI)에는 파라미터 값을 주지 않는다. CI 로그는 더 많은 사람이 본다. 기준이 없어 점검하지 않은 쿼리 수는
	 * {@code X-Unchecked-Queries} 헤더로 알린다.
	 */
	@PostMapping("/checks/run")
	ResponseEntity<List<CheckResponse>> checkAll(@TeamId long teamId, HttpServletRequest request) {
		Map<Long, String> names = queries.findAll(teamId)
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, MonitoredQuery::getName));
		boolean token = request.isUserInRole("CI");
		List<CheckResponse> checks = service.checkAll(teamId, Duration.ZERO)
			.stream()
			.map(result -> CheckResponse.from(result, names.get(result.getQueryId())))
			.map(check -> token ? check.withoutVariants() : check)
			.toList();
		return ResponseEntity.ok()
			.header("X-Unchecked-Queries", String.valueOf(Math.max(0, names.size() - checks.size())))
			.body(checks);
	}

}
