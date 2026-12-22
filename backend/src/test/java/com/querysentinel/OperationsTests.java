package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 실제 HTTP로 로그인과 CSRF를 확인하고, 실제 DB로 이력 정리를 확인한다. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OperationsTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
	}

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ScheduledTaskHolder tasks;

	private final CookieManager cookies = new CookieManager();

	private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

	@Test
	void dataNeedsLoginAndWritesNeedCsrfToken() throws Exception {
		assertThat(get("/api/queries").statusCode()).isEqualTo(401);
		assertThat(get("/api/dataset/export").statusCode()).isEqualTo(401);
		assertThat(get("/actuator/env").statusCode()).isIn(401, 403, 404);
		assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
		assertThat(get("/api/session").body()).isEqualTo("{\"authenticated\":false}");

		assertThat(login("wrong-password").statusCode()).isEqualTo(401);
		HttpResponse<String> loggedIn = login(MySqlContainers.PASSWORD);
		assertThat(loggedIn.statusCode()).isEqualTo(204);
		assertThat(loggedIn.headers().allValues("Set-Cookie")).anySatisfy(cookie -> assertThat(cookie)
			.startsWith("JSESSIONID")
			.contains("HttpOnly", "SameSite=Strict"));
		assertThat(get("/api/session").body()).isEqualTo("{\"authenticated\":true}");
		assertThat(get("/api/queries").statusCode()).isEqualTo(200);

		assertThat(post("/api/checks/run", "", false).statusCode()).isEqualTo(403);
		assertThat(post("/api/checks/run", "", true).statusCode()).isEqualTo(200);
		assertThat(post("/api/logout", "", true).statusCode()).isEqualTo(204);
		assertThat(get("/api/queries").statusCode()).isEqualTo(401);
	}

	@Test
	void scheduleIsOffByDefaultExceptCleanup() {
		assertThat(tasks.getScheduledTasks()).hasSize(1);
	}

	@Test
	void cleanupKeepsBaselineAndLatestCheck() {
		jdbc.sql("INSERT INTO monitored_query (name, sql_text, params, executable_sql, active, created_at) VALUES ('old', 'SELECT 1', '[]', 'SELECT 1', 1, NOW())")
			.update();
		long query = jdbc.sql("SELECT id FROM monitored_query WHERE name = 'old'").query(Long.class).single();
		long baseline = measurement(query, "BASELINE");
		check(query, baseline, measurement(query, "CURRENT"));
		long last = measurement(query, "CURRENT");
		check(query, baseline, last);

		tasks.getScheduledTasks().iterator().next().getTask().getRunnable().run();

		assertThat(jdbc.sql("SELECT id FROM measurement WHERE query_id = ? ORDER BY id").param(query).query(Long.class).list())
			.containsExactly(baseline, last);
		assertThat(jdbc.sql("SELECT current_id FROM check_result WHERE query_id = ?").param(query).query(Long.class).list())
			.containsExactly(last);
		jdbc.sql("DELETE FROM check_result WHERE query_id = ?").param(query).update();
		jdbc.sql("DELETE FROM measurement WHERE query_id = ?").param(query).update();
		jdbc.sql("DELETE FROM monitored_query WHERE id = ?").param(query).update();
	}

	private long measurement(long query, String kind) {
		jdbc.sql("INSERT INTO measurement (query_id, kind, exec_time_ms, rows_examined, rows_returned, plan, indexes, sample_count, measured_at, variant) "
				+ "VALUES (?, ?, 1, 1, 1, '[]', '[]', 5, NOW() - INTERVAL 100 DAY, 0)")
			.params(query, kind)
			.update();
		return jdbc.sql("SELECT MAX(id) FROM measurement").query(Long.class).single();
	}

	private void check(long query, long baseline, long current) {
		jdbc.sql("INSERT INTO check_result (query_id, baseline_id, current_id, status, reasons, plan_changed, checked_at, variant) "
				+ "VALUES (?, ?, ?, 'OK', '[]', 0, NOW() - INTERVAL 100 DAY, 0)")
			.params(query, baseline, current)
			.update();
	}

	private HttpResponse<String> get(String path) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).build(), BodyHandlers.ofString());
	}

	private HttpResponse<String> login(String password) throws Exception {
		return post("/api/login", "username=admin&password=" + password, true);
	}

	private HttpResponse<String> post(String path, String form, boolean withToken) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(BodyPublishers.ofString(form));
		if (withToken) {
			get("/api/session");
			String token = cookies.getCookieStore()
				.getCookies()
				.stream()
				.filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
				.findFirst()
				.orElseThrow()
				.getValue();
			request.header("X-XSRF-TOKEN", token);
		}
		return http.send(request.build(), BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

}
