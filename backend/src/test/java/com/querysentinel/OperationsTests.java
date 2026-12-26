package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 실제 HTTP로 로그인과 CSRF를 확인하고, 실제 DB로 이력 정리를 확인한다. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OperationsTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.metrics.token", () -> METRICS_TOKEN);
		// 테스트에서는 지표 내보내기가 기본으로 꺼진다
		registry.add("management.prometheus.metrics.export.enabled", () -> true);
	}

	private static final String METRICS_TOKEN = "test-metrics-token-of-32-characters";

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
		assertThat(get("/actuator/metrics").statusCode()).isEqualTo(401);
		assertThat(get("/actuator/metrics/querysentinel.jobs").statusCode()).isEqualTo(401);
		assertThat(get("/actuator/prometheus").statusCode()).isEqualTo(401);
		assertThat(scrape("wrong-token-wrong-token-wrong-token").statusCode()).isEqualTo(401);
		assertThat(scrape(METRICS_TOKEN).body()).contains("querysentinel_jobs{");
		assertThat(get("/api/session").body()).isEqualTo("{\"authenticated\":false,\"username\":null,\"role\":null,\"mustChangePassword\":false,\"sso\":false,\"ssoName\":null,\"teamName\":null}");

		assertThat(login("wrong-password").statusCode()).isEqualTo(401);
		HttpResponse<String> loggedIn = login(MySqlContainers.PASSWORD);
		assertThat(loggedIn.statusCode()).isEqualTo(204);
		assertThat(loggedIn.headers().allValues("Set-Cookie")).anySatisfy(cookie -> assertThat(cookie)
			.startsWith("SESSION")
			.contains("HttpOnly", "SameSite=Lax"));
		assertThat(get("/api/session").body()).contains("\"username\":\"admin\"", "\"role\":\"OPERATOR\"", "\"teamName\":\"기본 팀\"");
		assertThat(get("/api/queries").statusCode()).isEqualTo(200);
		assertThat(get("/actuator/metrics/querysentinel.jobs?tag=kind:llm").body()).contains("\"value\":0.0");
		// 로그인 세션으로는 안 되고, 수집 토큰은 다른 곳에 쓸 수 없다
		assertThat(get("/actuator/prometheus").statusCode()).isEqualTo(401);

		assertThat(post("/api/checks/run", "", false).statusCode()).isEqualTo(403);
		assertThat(post("/api/checks/run", "", true).statusCode()).isEqualTo(200);
		assertThat(post("/api/logout", "", true).statusCode()).isEqualTo(204);
		assertThat(get("/api/queries").statusCode()).isEqualTo(401);
	}

	@Test
	void rolesAreEnforcedRecordedAndRevokedAtOnce() throws Exception {
		login(MySqlContainers.PASSWORD);
		assertThat(json("POST", "/api/users", "{\"username\":\"Kim\",\"password\":\"short\",\"role\":\"VIEWER\"}").statusCode())
			.isEqualTo(400);
		HttpResponse<String> created = json("POST", "/api/users",
				"{\"username\":\"Kim\",\"password\":\"temporary-pw-1\",\"role\":\"VIEWER\"}");
		assertThat(created.statusCode()).isEqualTo(201);
		assertThat(created.body()).contains("\"username\":\"kim\"").doesNotContain("$2a$", "temporary");
		long kim = jdbc.sql("SELECT id FROM account WHERE username = 'kim'").query(Long.class).single();
		long admin = jdbc.sql("SELECT id FROM account WHERE username = 'admin'").query(Long.class).single();
		assertThat(json("PUT", "/api/users/" + admin, "{\"role\":\"VIEWER\",\"active\":true}").statusCode()).isEqualTo(409);

		OperationsTests viewer = new OperationsTests();
		viewer.port = port;
		assertThat(viewer.login("kim", "temporary-pw-1").statusCode()).isEqualTo(204);
		assertThat(viewer.get("/api/queries").statusCode()).isEqualTo(403);
		assertThat(viewer.get("/actuator/metrics").statusCode()).isEqualTo(403);
		assertThat(viewer.json("POST", "/api/account/password", "{\"current\":\"wrong\",\"next\":\"my-own-password\"}").statusCode())
			.isEqualTo(400);
		assertThat(viewer.json("POST", "/api/account/password", "{\"current\":\"temporary-pw-1\",\"next\":\"my-own-password\"}")
			.statusCode()).isEqualTo(204);
		assertThat(viewer.get("/api/queries").statusCode()).isEqualTo(401);

		assertThat(viewer.login("kim", "my-own-password").statusCode()).isEqualTo(204);
		assertThat(viewer.get("/api/queries").statusCode()).isEqualTo(200);
		for (String adminOnly : List.of("/api/users", "/api/audit", "/api/dataset/export", "/api/teams")) {
			assertThat(viewer.get(adminOnly).statusCode()).as(adminOnly).isEqualTo(403);
		}
		assertThat(viewer.json("POST", "/api/checks/run", "").statusCode()).isEqualTo(403);
		assertThat(viewer.json("DELETE", "/api/queries/1", "").statusCode()).isEqualTo(403);

		assertThat(json("PUT", "/api/users/" + kim, "{\"role\":\"EDITOR\",\"active\":true}").statusCode()).isEqualTo(200);
		assertThat(viewer.get("/api/queries").statusCode()).isEqualTo(401);
		viewer.login("kim", "my-own-password");
		assertThat(viewer.json("POST", "/api/checks/run", "").statusCode()).isEqualTo(200);
		assertThat(viewer.get("/api/users").statusCode()).isEqualTo(403);

		assertThat(json("PUT", "/api/users/" + kim, "{\"role\":\"EDITOR\",\"active\":false}").statusCode()).isEqualTo(200);
		assertThat(viewer.get("/api/queries").statusCode()).isEqualTo(401);
		assertThat(viewer.login("kim", "my-own-password").statusCode()).isEqualTo(401);
		viewer.login("my-secret-typed-as-name", "x");

		assertThat(jdbc.sql("SELECT CONCAT(username, ' ', action, ' ', status) FROM audit_log").query(String.class).list())
			.contains("kim POST /api/login 204", "kim POST /api/login 401", "kim POST /api/account/password 204",
					"kim POST /api/checks/run 403", "kim POST /api/checks/run 200", "kim DELETE /api/queries/1 403",
					"admin PUT /api/users/{id} 409", "(없는 계정) POST /api/login 401");
		assertThat(get("/api/audit?username=kim").body()).contains("POST /api/checks/run")
			.doesNotContain("password\":", "my-own-password", "temporary-pw-1");
		assertThat(jdbc.sql("SELECT detail FROM audit_log WHERE action = 'POST /api/users' AND status = 201 AND detail LIKE 'kim%'")
			.query(String.class)
			.single()).isEqualTo("kim VIEWER");
	}

	@Test
	void scheduleIsOffByDefaultExceptCleanup() {
		assertThat(cronTasks()).hasSize(1);
	}

	private List<CronTask> cronTasks() {
		return tasks.getScheduledTasks()
			.stream()
			.map(ScheduledTask::getTask)
			.filter(CronTask.class::isInstance)
			.map(CronTask.class::cast)
			.toList();
	}

	@Test
	void cleanupKeepsBaselineAndLatestCheck() {
		jdbc.sql("INSERT INTO monitored_query (team_id, name, sql_text, params, executable_sql, active, created_at) VALUES (1, 'old', 'SELECT 1', '[]', 'SELECT 1', 1, NOW())")
			.update();
		long query = jdbc.sql("SELECT id FROM monitored_query WHERE name = 'old'").query(Long.class).single();
		long baseline = measurement(query, "BASELINE");
		check(query, baseline, measurement(query, "CURRENT"));
		long last = measurement(query, "CURRENT");
		check(query, baseline, last);

		cronTasks().getFirst().getRunnable().run();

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

	private HttpResponse<String> scrape(String token) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus"))
			.header("Authorization", "Bearer " + token)
			.build();
		return HttpClient.newHttpClient().send(request, BodyHandlers.ofString());
	}

	private HttpResponse<String> login(String password) throws Exception {
		return login("admin", password);
	}

	private HttpResponse<String> login(String username, String password) throws Exception {
		return post("/api/login", "username=" + username + "&password=" + password, true);
	}

	private HttpResponse<String> json(String method, String path, String body) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "application/json")
			.header("X-XSRF-TOKEN", token())
			.method(method, BodyPublishers.ofString(body))
			.build(), BodyHandlers.ofString());
	}

	private String token() throws Exception {
		get("/api/session");
		return cookies.getCookieStore()
			.getCookies()
			.stream()
			.filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
			.findFirst()
			.orElseThrow()
			.getValue();
	}

	private HttpResponse<String> post(String path, String form, boolean withToken) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(BodyPublishers.ofString(form));
		if (withToken) {
			request.header("X-XSRF-TOKEN", token());
		}
		return http.send(request.build(), BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

}
