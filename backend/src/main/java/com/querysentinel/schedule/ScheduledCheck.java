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

	private static final String OUTAGE = "정기 점검을 하지 못했습니다. DB에 연결할 수 있는지 확인하세요. 복구될 때까지 다시 알리지 않습니다.";

	private static final String RECOVERED = "정기 점검을 다시 할 수 있게 됐습니다.";

	private final QueryService queries;

	private final CheckService checkService;

	private final ScheduleState state;

	private final AlertState alertState;

	private final AlertSender alerts;

	/** 도구 DB가 끊겨 점검을 못 한다고 알린 상태인지 */
	private boolean toolOutageAlerted;

	ScheduledCheck(QueryService queries, CheckService checkService, ScheduleState state, AlertState alertState, AlertSender alerts) {
		this.queries = queries;
		this.checkService = checkService;
		this.state = state;
		this.alertState = alertState;
		this.alerts = alerts;
	}

	@Scheduled(cron = "${querysentinel.schedule.check-cron}", zone = "Asia/Seoul")
	synchronized void run() {
		boolean mine;
		try {
			mine = state.claim();
			toolOutageAlerted = toolOutageAlerted && !alerts.send(RECOVERED);
		}
		catch (DataAccessException e) {
			// 알렸다는 사실도 저장할 수 없으므로 서버마다 한 번씩 알린다
			log.error("도구 DB에 연결하지 못해 정기 점검을 하지 못했습니다", e);
			toolOutageAlerted = toolOutageAlerted || alerts.send(OUTAGE);
			return;
		}
		if (!mine) {
			return;
		}
		try {
			List<CheckResult> results = checkService.checkAll();
			if (state.outageAlerted() && alerts.send(RECOVERED)) {
				state.outageAlerted(false);
			}
			alertChanges(results);
		}
		catch (ApiException e) {
			log.warn("정기 점검을 건너뛰었습니다: {}", e.getMessage());
		}
		catch (DatabaseUnavailableException e) {
			log.error("정기 점검을 하지 못했습니다", e);
			if (!state.outageAlerted() && alerts.send(OUTAGE)) {
				state.outageAlerted(true);
			}
		}
		catch (DataAccessException e) {
			log.error("점검 결과를 저장하지 못했습니다", e);
			toolOutageAlerted = toolOutageAlerted || alerts.send(OUTAGE);
		}
	}

	private void alertChanges(List<CheckResult> results) {
		Map<Long, Status> alerted = alertState.all();
		Map<Long, String> names = queries.findAll()
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, MonitoredQuery::getName));
		Set<Long> slowLastTime = state.slowLastTime();
		Set<Long> slowNow = results.stream()
			.filter(ScheduledCheck::isMildSlowdown)
			.map(CheckResult::getQueryId)
			.collect(Collectors.toSet());
		state.slowLastTime(slowNow);
		List<AlertSender.Change> changes = results.stream()
			// 시간만 느려진 경고는 한 번 더 나와야 알린다
			.filter(result -> !slowNow.contains(result.getQueryId()) || slowLastTime.contains(result.getQueryId()))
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
