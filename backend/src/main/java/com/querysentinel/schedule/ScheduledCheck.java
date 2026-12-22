package com.querysentinel.schedule;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckService;
import com.querysentinel.judge.Status;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 정해진 시각마다 전체를 점검하고, 마지막으로 알린 상태와 달라진 쿼리만 알린다. 점검 자체를 못 하게 돼도 한 번 알린다. */
@Component
class ScheduledCheck {

	private static final Logger log = LoggerFactory.getLogger(ScheduledCheck.class);

	private final QueryService queries;

	private final CheckService checkService;

	private final AlertState alertState;

	private final AlertSender alerts;

	/** 지난 정기 점검에서 시간만 느려져 경고가 된 쿼리. 한 번 더 나와야 알린다 */
	private Set<Long> slowLastTime = Set.of();

	/** 점검을 못 한다고 알린 상태인지 */
	private boolean outageAlerted;

	ScheduledCheck(QueryService queries, CheckService checkService, AlertState alertState, AlertSender alerts) {
		this.queries = queries;
		this.checkService = checkService;
		this.alertState = alertState;
		this.alerts = alerts;
	}

	@Scheduled(cron = "${querysentinel.schedule.check-cron}", zone = "Asia/Seoul")
	synchronized void run() {
		try {
			List<CheckResult> results = checkService.checkAll();
			if (outageAlerted && alerts.send("정기 점검을 다시 할 수 있게 됐습니다.")) {
				outageAlerted = false;
			}
			alertChanges(results);
		}
		catch (ApiException e) {
			log.warn("정기 점검을 건너뛰었습니다: {}", e.getMessage());
		}
		catch (DatabaseUnavailableException | DataAccessException e) {
			log.error("정기 점검을 하지 못했습니다", e);
			if (!outageAlerted) {
				outageAlerted = alerts.send("정기 점검을 하지 못했습니다. DB에 연결할 수 있는지 확인하세요. 복구될 때까지 다시 알리지 않습니다.");
			}
		}
	}

	private void alertChanges(List<CheckResult> results) {
		Map<Long, Status> alerted = alertState.all();
		Map<Long, String> names = queries.findAll()
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, MonitoredQuery::getName));
		Set<Long> slowOnce = results.stream()
			.filter(ScheduledCheck::isMildSlowdown)
			.map(CheckResult::getQueryId)
			.filter(id -> !slowLastTime.contains(id))
			.collect(Collectors.toSet());
		slowLastTime = results.stream()
			.filter(ScheduledCheck::isMildSlowdown)
			.map(CheckResult::getQueryId)
			.collect(Collectors.toSet());
		List<AlertSender.Change> changes = results.stream()
			.filter(result -> !slowOnce.contains(result.getQueryId()))
			.filter(result -> names.containsKey(result.getQueryId()))
			.map(result -> new AlertSender.Change(result.getQueryId(), names.get(result.getQueryId()),
					alerted.getOrDefault(result.getQueryId(), Status.OK), result.getStatus(), result.getReasons()))
			.filter(change -> change.before() != change.after())
			.toList();
		log.info("정기 점검: {}개 점검, 알릴 상태 변화 {}개", results.size(), changes.size());
		if (!changes.isEmpty() && alerts.send(changes)) {
			alertState.delivered(changes);
		}
	}

	/** 실행 계획도 읽는 행도 그대로인 경고는 그 순간의 부하 때문일 수 있다. */
	private static boolean isMildSlowdown(CheckResult result) {
		return result.getStatus() == Status.WARN && !result.isPlanChanged()
				&& (result.getRowsRatio() == null || result.getRowsRatio() <= 1);
	}

}
