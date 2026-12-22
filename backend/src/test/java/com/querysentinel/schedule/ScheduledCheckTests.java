package com.querysentinel.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckResultRepository;
import com.querysentinel.judge.CheckService;
import com.querysentinel.judge.Status;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScheduledCheckTests {

	private final QueryService queries = mock();

	private final CheckService checkService = mock();

	private final CheckResultRepository checks = mock();

	private final AlertSender alerts = mock();

	private final ScheduledCheck scheduled = new ScheduledCheck(queries, checkService, checks, alerts);

	@BeforeEach
	void oneQuery() {
		MonitoredQuery query = mock();
		when(query.getId()).thenReturn(1L);
		when(query.getName()).thenReturn("q");
		when(queries.findAll()).thenReturn(List.of(query));
	}

	@Test
	void alertsOnlyWhenStatusChanges() {
		results(Status.OK, Status.FAIL);
		scheduled.run();
		verify(alerts).send(List.of(new AlertSender.Change(1, "q", Status.OK, Status.FAIL, List.of("이유"))));
	}

	@Test
	void staysQuietWhileTheSameProblemContinues() {
		results(Status.FAIL, Status.FAIL);
		scheduled.run();
		verify(alerts, never()).send(any());
	}

	@Test
	void skipsWhenAnotherCheckIsRunning() {
		when(checkService.checkAll()).thenThrow(ApiException.conflict("진행 중"));
		scheduled.run();
		verify(alerts, never()).send(any());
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
			sender("http://127.0.0.1:" + server.getAddress().getPort() + "/hook").send(List.of(new AlertSender.Change(3,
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
		sender("http://127.0.0.1:1/none").send(List.of(new AlertSender.Change(1, "q", Status.OK, Status.WARN, List.of())));
		sender("").send(List.of());
	}

	private static AlertSender sender(String url) {
		return new AlertSender(new QsProperties(null, null, null, null, null, null,
				new QsProperties.Schedule("-", url, "https://qs.example.com", 90)));
	}

	private void results(Status before, Status after) {
		List<CheckResult> previous = List.of(result(before));
		List<CheckResult> current = List.of(result(after));
		when(checks.findLatest(any())).thenReturn(previous);
		when(checkService.checkAll()).thenReturn(current);
	}

	private static CheckResult result(Status status) {
		CheckResult result = mock();
		when(result.getQueryId()).thenReturn(1L);
		when(result.getStatus()).thenReturn(status);
		when(result.getReasons()).thenReturn(List.of("이유"));
		return result;
	}

}
