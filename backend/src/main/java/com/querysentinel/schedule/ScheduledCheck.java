package com.querysentinel.schedule;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckResultRepository;
import com.querysentinel.judge.CheckService;
import com.querysentinel.judge.Status;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 정해진 시각마다 전체를 점검하고, 상태가 달라진 쿼리만 알린다. 같은 문제를 점검할 때마다 다시 알리지 않는다. */
@Component
class ScheduledCheck {

	private static final Logger log = LoggerFactory.getLogger(ScheduledCheck.class);

	private final QueryService queries;

	private final CheckService checkService;

	private final CheckResultRepository checks;

	private final AlertSender alerts;

	ScheduledCheck(QueryService queries, CheckService checkService, CheckResultRepository checks, AlertSender alerts) {
		this.queries = queries;
		this.checkService = checkService;
		this.checks = checks;
		this.alerts = alerts;
	}

	@Scheduled(cron = "${querysentinel.schedule.check-cron}", zone = "Asia/Seoul")
	void run() {
		Map<Long, String> names = queries.findAll()
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, MonitoredQuery::getName));
		Map<Long, Status> before = checks.findLatest(names.keySet())
			.stream()
			.collect(Collectors.toMap(CheckResult::getQueryId, CheckResult::getStatus));
		List<CheckResult> results;
		try {
			results = checkService.checkAll();
		}
		catch (ApiException | DatabaseUnavailableException e) {
			log.warn("정기 점검을 하지 못했습니다: {}", e.getMessage());
			return;
		}
		Function<CheckResult, Status> previous = result -> before.getOrDefault(result.getQueryId(), Status.OK);
		List<AlertSender.Change> changes = results.stream()
			.filter(result -> result.getStatus() != previous.apply(result))
			.map(result -> new AlertSender.Change(result.getQueryId(), names.getOrDefault(result.getQueryId(), "?"),
					previous.apply(result), result.getStatus(), result.getReasons()))
			.toList();
		log.info("정기 점검: {}개 점검, {}개 상태 변화", results.size(), changes.size());
		if (!changes.isEmpty()) {
			alerts.send(changes);
		}
	}

}
