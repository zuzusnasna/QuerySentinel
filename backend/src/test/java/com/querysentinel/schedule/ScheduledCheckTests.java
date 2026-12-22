package com.querysentinel.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckService;
import com.querysentinel.judge.Status;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class ScheduledCheckTests {

	private final TeamService teams = mock();

	private final QueryService queries = mock();

	private final CheckService checkService = mock();

	private final ScheduleState state = mock();

	private final AlertState alertState = mock();

	private final AlertSender alerts = mock();

	private final ScheduledCheck scheduled = new ScheduledCheck(teams, queries, checkService, state, alertState, alerts);

	@BeforeEach
	void oneQuery() {
		when(state.claim()).thenReturn(true);
		when(teams.ids()).thenReturn(List.of(1L));
		MonitoredQuery query = mock();
		when(query.getId()).thenReturn(1L);
		when(query.getName()).thenReturn("q");
		when(queries.findAll(anyLong())).thenReturn(List.of(query));
	}

	@Test
	void alertsOnlyWhenStatusChanges() {
		results(Status.OK, Status.FAIL);
		List<AlertSender.Change> changes = List.of(new AlertSender.Change(1, "q", Status.OK, Status.FAIL, List.of("이유")));
		when(alerts.send(1, changes)).thenReturn(true);
		scheduled.run();
		verify(alertState).delivered(changes);
	}

	@Test
	void undeliveredChangeIsNotRecordedSoItIsSentAgain() {
		results(Status.OK, Status.FAIL);
		scheduled.run();
		scheduled.run();
		verify(alerts, times(2)).send(anyLong(), anyList());
		verify(alertState, never()).delivered(any());
	}

	@Test
	void slowdownByTimeAloneIsAlertedOnlyWhenItRepeats() {
		results(Status.OK, Status.WARN);
		scheduled.run();
		verify(alerts, never()).send(anyLong(), anyList());
		verify(state).slowLastTime(1, Set.of(1L));
		when(state.slowLastTime(1)).thenReturn(Set.of(1L));
		scheduled.run();
		verify(alerts, times(1)).send(anyLong(), anyList());
	}

	@Test
	void outageIsAlertedOnceAndThenRecovery() {
		when(alerts.send(anyLong(), anyString())).thenReturn(true);
		DatabaseUnavailableException down = mock();
		when(checkService.checkAll(anyLong(), any())).thenThrow(down);
		scheduled.run();
		verify(state).outageAlerted(1, true);
		when(state.outageAlerted(1)).thenReturn(true);
		scheduled.run();
		verify(alerts, times(1)).send(eq(1L), contains("하지 못했습니다"));

		results(Status.OK, Status.OK);
		scheduled.run();
		verify(alerts, times(1)).send(eq(1L), contains("다시 할 수 있게"));
		verify(alerts, never()).send(anyLong(), anyList());
	}

	@Test
	void oneTeamsOutageDoesNotStopOrReachAnotherTeam() {
		results(Status.OK, Status.FAIL);
		when(teams.ids()).thenReturn(List.of(2L, 1L));
		DatabaseUnavailableException down = mock();
		doThrow(down).when(checkService).checkAll(eq(2L), any());
		scheduled.run();
		verify(alerts).send(eq(2L), contains("하지 못했습니다"));
		verify(alerts).send(eq(1L), anyList());
		verify(alerts, never()).send(eq(2L), anyList());
		verify(alerts, never()).send(eq(1L), anyString());
	}

	@Test
	void onlyTheServerThatClaimsTheTurnChecks() {
		when(state.claim()).thenReturn(false);
		scheduled.run();
		verify(checkService, never()).checkAll(anyLong(), any());
	}

	@Test
	void toolDatabaseOutageIsAlertedOnceEvenThoughItCannotBeStored() {
		when(alerts.send(anyLong(), anyString())).thenReturn(true);
		when(state.claim()).thenThrow(new DataAccessResourceFailureException("down"));
		scheduled.run();
		scheduled.run();
		verify(alerts, times(1)).send(eq(1L), contains("하지 못했습니다"));

		doReturn(false).when(state).claim();
		scheduled.run();
		scheduled.run();
		verify(alerts, times(1)).send(eq(1L), contains("다시 할 수 있게"));
	}

	@Test
	void staysQuietWhileTheSameProblemContinues() {
		results(Status.FAIL, Status.FAIL);
		scheduled.run();
		verify(alerts, never()).send(anyLong(), anyList());
	}

	@Test
	void skipsWhenAnotherCheckIsRunning() {
		when(checkService.checkAll(anyLong(), any())).thenThrow(ApiException.conflict("진행 중"));
		scheduled.run();
		verify(alerts, never()).send(anyLong(), anyList());
		verify(alerts, never()).send(anyLong(), anyString());
	}

	@Test
	void sendsReadableTextWithoutRawErrorsOrMentions() throws Exception {
		AtomicReference<String> received = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/hook", exchange -> {
			received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		server.start();
		try {
			sender("http://127.0.0.1:" + server.getAddress().getPort() + "/hook").send(1, List.of(new AlertSender.Change(3,
					"<!channel> 주문", Status.OK, Status.FAIL, List.of("쿼리를 실행하지 못했습니다: secret-table"))));
		}
		finally {
			server.stop(0);
		}
		assertThat(received.get()).contains("정상 → 실패", "&lt;!channel&gt;", "https://qs.example.com/queries/3")
			.doesNotContain("secret-table", "<!channel>");
	}

	@Test
	void brokenWebhookDoesNotFailTheCheck() {
		assertThat(sender("http://127.0.0.1:1/none")
			.send(1, List.of(new AlertSender.Change(1, "q", Status.OK, Status.WARN, List.of())))).isFalse();
		assertThat(sender("").send(1, List.of())).isFalse();
	}

	private static AlertSender sender(String url) {
		TeamService teams = mock();
		when(teams.alertWebhook(1)).thenReturn(url);
		return new AlertSender(teams, new QsProperties(null, null, null, null, null, null,
				new QsProperties.Schedule("-", null, "https://qs.example.com", 90, 365), null));
	}

	private void results(Status before, Status after) {
		List<CheckResult> current = List.of(result(after));
		when(alertState.all()).thenReturn(Map.of(1L, before));
		doReturn(current).when(checkService).checkAll(anyLong(), any());
	}

	private static CheckResult result(Status status) {
		CheckResult result = mock();
		when(result.getQueryId()).thenReturn(1L);
		when(result.getStatus()).thenReturn(status);
		when(result.getReasons()).thenReturn(List.of("이유"));
		return result;
	}

}
