package com.querysentinel.schedule;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckService;
import com.querysentinel.judge.Status;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 정해진 시각마다 모든 팀을 점검하고, 마지막으로 알린 상태와 달라진 쿼리만 알린다. 점검 자체를 못 하게 돼도 한 번 알린다. */
@Component
class ScheduledCheck {

	private static final Logger log = LoggerFactory.getLogger(ScheduledCheck.class);

	private static final String OUTAGE = "정기 점검을 하지 못했습니다. DB에 연결할 수 있는지 확인하세요. 복구될 때까지 다시 알리지 않습니다.";

	private static final String RECOVERED = "정기 점검을 다시 할 수 있게 됐습니다.";

	/** 다른 팀이 화면에서 누른 점검이 끝나기를 기다리는 시간 */
	private static final Duration MAX_WAIT = Duration.ofMinutes(10);

	private final TeamService teams;

	private final TeamDatabases databases;

	private final int parallelServers;

	private final QueryService queries;

	private final CheckService checkService;

	private final ScheduleState state;

	private final AlertState alertState;

	private final AlertSender alerts;

	private final AlertMutes mutes;

	/** 도구 DB가 끊겨 점검을 못 한다고 알린 상태인지 */
	private boolean toolOutageAlerted;

	ScheduledCheck(TeamService teams, TeamDatabases databases, QueryService queries, CheckService checkService,
			ScheduleState state, AlertState alertState, AlertSender alerts, AlertMutes mutes, QsProperties properties) {
		this.mutes = mutes;
		this.databases = databases;
		this.parallelServers = properties.measure().parallelServers();
		this.teams = teams;
		this.queries = queries;
		this.checkService = checkService;
		this.state = state;
		this.alertState = alertState;
		this.alerts = alerts;
	}

	@Scheduled(cron = "${querysentinel.schedule.check-cron}", zone = "Asia/Seoul")
	synchronized void run() {
		List<Long> mine;
		try {
			mine = state.claim() ? teams.ids() : List.of();
			toolOutageAlerted = toolOutageAlerted && !alerts.send(TeamService.DEFAULT_TEAM, RECOVERED);
		}
		catch (DataAccessException e) {
			toolOutage(e);
			return;
		}
		try {
			checkByServer(mine);
		}
		catch (DataAccessException e) {
			toolOutage(e);
		}
	}

	/** DB 서버가 다른 팀은 동시에, 같은 팀끼리는 차례로 점검하고 모두 끝날 때까지 기다린다. */
	private void checkByServer(List<Long> teamIds) {
		Map<String, List<Long>> byServer = new LinkedHashMap<>();
		List<String> servers = runAll(teamIds.stream().map(teamId -> (Callable<String>) () -> server(teamId)).toList());
		for (int i = 0; i < teamIds.size(); i++) {
			byServer.computeIfAbsent(servers.get(i), server -> new ArrayList<>()).add(teamIds.get(i));
		}
		runAll(byServer.values().stream().map(group -> (Callable<Void>) () -> {
			group.forEach(this::check);
			return null;
		}).toList());
	}

	/** 연결할 수 없는 팀은 다른 팀을 막지 않게 따로 둔다. */
	private String server(long teamId) {
		try {
			return databases.of(teamId).target().serverId();
		}
		catch (DatabaseUnavailableException | ApiException e) {
			return "team:" + teamId;
		}
	}

	/** 모두 끝난 뒤 순서대로 결과를 준다. 하나가 실패하면 나머지가 끝난 뒤 그 오류를 던진다. */
	private <T> List<T> runAll(List<Callable<T>> tasks) {
		try (ExecutorService workers = Executors.newFixedThreadPool(parallelServers)) {
			List<T> results = new ArrayList<>();
			for (Future<T> done : workers.invokeAll(tasks)) {
				results.add(done.get());
			}
			return results;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("정기 점검이 중단됐습니다.", e);
		}
		catch (ExecutionException e) {
			throw e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(e.getCause());
		}
	}

	/** 도구 DB가 없으면 팀을 알 수 없고 알렸다는 사실도 저장할 수 없으므로, 기본 팀에 서버마다 한 번씩 알린다. */
	private void toolOutage(DataAccessException e) {
		log.error("도구 DB를 쓸 수 없어 정기 점검을 하지 못했습니다", e);
		toolOutageAlerted = toolOutageAlerted || alerts.send(TeamService.DEFAULT_TEAM, OUTAGE);
	}

	/** 한 팀의 DB가 꺼져 있어도 다음 팀은 점검한다. */
	private void check(long teamId) {
		try {
			List<CheckResult> results = checkService.checkAll(teamId, MAX_WAIT);
			if (state.outageAlerted(teamId) && alerts.send(teamId, RECOVERED)) {
				state.outageAlerted(teamId, false);
			}
			alertChanges(teamId, results);
		}
		catch (ApiException e) {
			log.warn("팀 {}의 정기 점검을 건너뛰었습니다: {}", teamId, e.getMessage());
		}
		catch (DatabaseUnavailableException e) {
			log.error("팀 {}의 정기 점검을 하지 못했습니다", teamId, e);
			if (!state.outageAlerted(teamId) && alerts.send(teamId, OUTAGE)) {
				state.outageAlerted(teamId, true);
			}
		}
	}

	private void alertChanges(long teamId, List<CheckResult> results) {
		Map<Long, Status> alerted = alertState.all();
		Map<Long, MonitoredQuery> monitored = queries.findAll(teamId)
			.stream()
			.collect(Collectors.toMap(MonitoredQuery::getId, Function.identity()));
		Map<Long, AlertMutes.Mute> muted = mutes.ofTeam(teamId);
		// 고쳐진 뒤 다시 나빠지면 새 문제이므로 끈 것을 푼다
		results.stream()
			.filter(result -> result.getStatus() == Status.OK && muted.containsKey(result.getQueryId()))
			.forEach(result -> mutes.unmute(result.getQueryId()));
		Set<Long> slowLastTime = state.slowLastTime(teamId);
		Set<Long> slowNow = results.stream()
			.filter(ScheduledCheck::isMildSlowdown)
			.map(CheckResult::getQueryId)
			.collect(Collectors.toSet());
		state.slowLastTime(teamId, slowNow);
		List<AlertSender.Change> changes = results.stream()
			// 시간만 느려진 경고는 한 번 더 나와야 알린다
			.filter(result -> !slowNow.contains(result.getQueryId()) || slowLastTime.contains(result.getQueryId()))
			.filter(result -> monitored.containsKey(result.getQueryId()))
			.filter(result -> !muted.containsKey(result.getQueryId())
					|| !muted.get(result.getQueryId()).covers(result.getStatus()))
			.map(result -> new AlertSender.Change(result.getQueryId(), monitored.get(result.getQueryId()).getName(),
					monitored.get(result.getQueryId()).getOwner(),
					alerted.getOrDefault(result.getQueryId(), Status.OK), result.getStatus(), result.getReasons()))
			.filter(change -> change.before() != change.after())
			.toList();
		log.info("팀 {} 정기 점검: {}개 점검, 알릴 상태 변화 {}개", teamId, results.size(), changes.size());
		if (!changes.isEmpty() && alerts.send(teamId, changes)) {
			alertState.delivered(changes);
		}
	}

	/** 실행 계획도 읽는 행도 그대로인 경고는 그 순간의 부하 때문일 수 있다. */
	private static boolean isMildSlowdown(CheckResult result) {
		return result.getStatus() == Status.WARN && !result.isPlanChanged()
				&& (result.getRowsRatio() == null || result.getRowsRatio() <= 1);
	}

}
