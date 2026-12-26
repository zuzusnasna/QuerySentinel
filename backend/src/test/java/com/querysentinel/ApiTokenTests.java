package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import com.querysentinel.account.LoginLimiter;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 로그인 없이 토큰만으로 점검을 돌리는 CI의 요청. 토큰은 자기 팀의 점검 말고는 아무것도 못 한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
class ApiTokenTests {

	private static final String PASSWORD = "temporary-pw-1";

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	LoginLimiter limiter;

	private long query;

	@BeforeAll
	void accountsAndBaseline() throws Exception {
		long team = send("admin", "POST", "/api/teams", Map.of("name", "토큰팀"), 201).get("id").asLong();
		for (var account : Map.of("api-admin", "ADMIN", "api-editor", "EDITOR").entrySet()) {
			send("admin", "POST", "/api/users", Map.of("username", account.getKey(), "password", PASSWORD, "role",
					account.getValue(), "teamId", team), 201);
		}
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username LIKE 'api-%'").update();
		query = send("admin", "POST", "/api/queries",
				Map.of("name", "주문 조회", "sql", "SELECT id FROM orders WHERE id = 1", "params", List.of()), 201)
			.get("id")
			.asLong();
		send("admin", "POST", "/api/queries/" + query + "/baseline", null, 200);
	}

	@Test
	void tokenRunsOnlyItsTeamsChecks() throws Exception {
		JsonNode issued = issue("admin", "ci");
		String token = issued.get("token").asString();
		assertThat(token).startsWith("qs_").hasSizeGreaterThan(40);

		// 로그인도 CSRF 토큰도 없이 점검한다
		MockHttpServletResponse run = withToken(token, "POST", "/api/checks/run", 200);
		// 다른 테스트가 기본 팀에 남긴 쿼리가 함께 올 수 있다
		assertThat(json.readTree(run.getContentAsString())).anySatisfy(check -> {
			assertThat(check.get("queryId").asLong()).isEqualTo(query);
			assertThat(check.get("queryName").asString()).isEqualTo("주문 조회");
		});
		assertThat(run.getCookies()).isEmpty();
		// 파라미터 값은 개인 정보일 수 있어 토큰에는 주지 않는다. 로그인한 화면에는 그대로 준다
		assertThat(json.readTree(run.getContentAsString()))
			.allSatisfy(check -> assertThat(check.get("variants")).isEmpty());
		assertThat(send("admin", "POST", "/api/queries/" + query + "/check", null, 200).get("variants")).isNotEmpty();

		for (String path : List.of("/api/queries", "/api/tokens", "/api/users", "/api/audit", "/api/session")) {
			withToken(token, "GET", path, 403);
		}
		withToken(token, "POST", "/api/queries/" + query + "/baseline", 403);
		withToken(token, "POST", "/api/tokens", 403);
		withToken(token + "x", "POST", "/api/checks/run", 401);

		// 다른 팀의 토큰은 자기 팀의 것만 본다. 잴 것이 없으면 빈 목록이다
		String other = issue("api-admin", "ci").get("token").asString();
		assertThat(withToken(other, "POST", "/api/checks/run", 200).getContentAsString()).isEqualTo("[]");
	}

	@Test
	void revokedTokenStopsAndOnlyTheHashIsStored() throws Exception {
		JsonNode issued = issue("api-admin", "old");
		String token = issued.get("token").asString();
		long id = issued.get("id").asLong();

		assertThat(jdbc.sql("SELECT token_hash FROM api_token WHERE id = ?").param(id).query(String.class).single())
			.hasSize(64)
			.doesNotContain(token.substring(3));
		assertThat(send("api-admin", "GET", "/api/tokens", null, 200).toString()).contains("\"old\"")
			.doesNotContain(token);

		// 다른 팀은 보지도 폐기하지도 못한다
		assertThat(send("admin", "GET", "/api/tokens", null, 200).toString()).doesNotContain("\"old\"");
		call("admin", "DELETE", "/api/tokens/" + id, null, 404);
		withToken(token, "POST", "/api/checks/run", 200);

		call("api-admin", "DELETE", "/api/tokens/" + id, null, 204);
		withToken(token, "POST", "/api/checks/run", 401);
		assertThat(send("api-admin", "GET", "/api/tokens", null, 200).toString()).contains("\"revokedAt\":\"");

		List<String> records = jdbc.sql("SELECT CONCAT_WS(' ', username, action, status, detail) FROM audit_log")
			.query(String.class)
			.list();
		assertThat(records).contains("api-admin POST /api/tokens 201 old", "api-admin DELETE /api/tokens/{id} 204 old",
				"token#" + id + " old POST /api/checks/run 200", "token#" + id + " old POST /api/checks/run 401 폐기한 토큰");
		assertThat(records.toString()).doesNotContain(token);
	}

	/** 기준이 없는 쿼리는 점검하지 않는다. 게이트가 그 사실을 모르고 통과시키지 않게 몇 개인지 알려 준다. */
	@Test
	void tellsHowManyQueriesWereNotChecked() throws Exception {
		String token = issue("admin", "count").get("token").asString();
		// 다른 테스트가 남긴 쿼리도 함께 세므로 늘어난 수를 본다
		int before = unchecked(token);
		long id = send("admin", "POST", "/api/queries",
				Map.of("name", "기준 없음", "sql", "SELECT id FROM orders WHERE id = 2", "params", List.of()), 201)
			.get("id")
			.asLong();
		assertThat(unchecked(token)).isEqualTo(before + 1);
		call("admin", "DELETE", "/api/queries/" + id, null, 204);
	}

	private int unchecked(String token) throws Exception {
		return Integer.parseInt(withToken(token, "POST", "/api/checks/run", 200).getHeader("X-Unchecked-Queries"));
	}

	/** 앞단의 인증 프록시가 붙이는 Authorization 헤더는 우리 토큰이 아니다. 로그인한 화면이 그대로 동작해야 한다. */
	@Test
	void foreignBearerHeaderDoesNotReplaceTheLogin() throws Exception {
		perform(MockMvcRequestBuilders.request(HttpMethod.GET, URI.create("/api/queries"))
			.header("Authorization", "Bearer eyJhbGciOiJSUzI1NiJ9.proxy.token")
			.with(user(accounts.loadUserByUsername("api-admin"))), 200);
	}

	@Test
	void onlyManagersIssueTokens() throws Exception {
		call("api-editor", "GET", "/api/tokens", null, 403);
		call("api-editor", "POST", "/api/tokens", Map.of("name", "mine"), 403);
		call("api-admin", "POST", "/api/tokens", Map.of("name", " "), 400);
		call("api-admin", "POST", "/api/tokens", Map.of("name", "x".repeat(31)), 400);
	}

	/** 발급한 사람이 더는 토큰을 만들 수 없게 되면 그 사람의 토큰도 막힌다. */
	@Test
	void tokenDiesWithItsIssuersPermission() throws Exception {
		long team = jdbc.sql("SELECT team_id FROM account WHERE username = 'api-admin'").query(Long.class).single();
		long id = send("admin", "POST", "/api/users",
				Map.of("username", "api-leaver", "password", PASSWORD, "role", "ADMIN", "teamId", team), 201)
			.get("id")
			.asLong();
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = 'api-leaver'").update();
		String token = issue("api-leaver", "leaver").get("token").asString();
		withToken(token, "POST", "/api/checks/run", 200);

		for (var change : List.of(Map.of("role", "EDITOR", "active", true), Map.of("role", "ADMIN", "active", false),
				Map.of("role", "ADMIN", "active", true, "teamId", 1))) {
			send("admin", "PUT", "/api/users/" + id, change, 200);
			withToken(token, "POST", "/api/checks/run", 401);
		}
		assertThat(send("api-admin", "GET", "/api/tokens", null, 200).toString()).contains("\"issuerAllowed\":false");
		// 운영 권한은 어느 팀의 토큰이든 만들 수 있던 사람이다
		send("admin", "PUT", "/api/users/" + id, Map.of("role", "OPERATOR", "active", true, "teamId", 1), 200);
		withToken(token, "POST", "/api/checks/run", 200);
		send("admin", "PUT", "/api/users/" + id, Map.of("role", "VIEWER", "active", false), 200);
		assertThat(jdbc.sql("SELECT detail FROM audit_log WHERE status = 401 AND username LIKE '% leaver'")
			.query(String.class)
			.list()).contains("발급한 계정의 권한 없음");
	}

	/** 비밀번호를 재설정하는 것은 계정을 남이 썼을지 모를 때다. 그동안 만든 토큰도 믿을 수 없다. */
	@Test
	void passwordResetRevokesTheAccountsTokens() throws Exception {
		long team = jdbc.sql("SELECT team_id FROM account WHERE username = 'api-admin'").query(Long.class).single();
		long id = send("admin", "POST", "/api/users",
				Map.of("username", "api-reset", "password", PASSWORD, "role", "ADMIN", "teamId", team), 201)
			.get("id")
			.asLong();
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = 'api-reset'").update();
		String token = issue("api-reset", "reset").get("token").asString();
		String others = issue("api-admin", "kept").get("token").asString();

		// 본인이 평소에 바꾸는 것은 토큰에 영향이 없다
		call("api-reset", "POST", "/api/account/password", Map.of("current", PASSWORD, "next", "changed-pw-123"), 204);
		withToken(token, "POST", "/api/checks/run", 200);

		call("admin", "POST", "/api/users/" + id + "/password", Map.of("password", "temporary-pw-2"), 204);
		withToken(token, "POST", "/api/checks/run", 401);
		withToken(others, "POST", "/api/checks/run", 200);
		assertThat(jdbc.sql("SELECT detail FROM audit_log WHERE action = 'POST /api/users/{id}/password'")
			.query(String.class)
			.list()).contains("api-reset, 토큰 1개 폐기");
	}

	@Test
	void tokensExpireUnlessAskedNotTo() throws Exception {
		JsonNode byDefault = issue("api-admin", "default");
		assertThat(daysLeft(byDefault)).isEqualTo(90);
		assertThat(daysLeft(send("api-admin", "POST", "/api/tokens", Map.of("name", "short", "expiresInDays", 7), 201)))
			.isEqualTo(7);
		JsonNode forever = send("api-admin", "POST", "/api/tokens", Map.of("name", "forever", "neverExpires", true), 201);
		assertThat(forever.get("expiresAt").isNull()).isTrue();
		withToken(forever.get("token").asString(), "POST", "/api/checks/run", 200);

		for (var wrong : List.of(Map.of("name", "a", "expiresInDays", 0), Map.of("name", "a", "expiresInDays", 366),
				Map.of("name", "a", "expiresInDays", 7, "neverExpires", true))) {
			call("api-admin", "POST", "/api/tokens", wrong, 400);
		}

		jdbc.sql("UPDATE api_token SET expires_at = ? WHERE id = ?")
			.params(LocalDateTime.now().minusSeconds(1), byDefault.get("id").asLong())
			.update();
		withToken(byDefault.get("token").asString(), "POST", "/api/checks/run", 401);
	}

	@Test
	void wrongTokensAreLimitedPerAddress() throws Exception {
		String token = issue("api-admin", "limited").get("token").asString();
		for (int attempt = 0; attempt < 20; attempt++) {
			fromAddress("203.0.113.9", "qs_wrong" + attempt, 401);
		}
		// 주소를 함께 쓰는 CI가 남의 실패 때문에 멈추지 않게, 쓸 수 있는 토큰은 막지 않는다
		fromAddress("203.0.113.9", "qs_wrong", 429);
		fromAddress("203.0.113.9", token, 200);
		fromAddress("203.0.113.10", "qs_wrong", 401);
		assertThat(limiter.isBlocked("admin", "203.0.113.9")).isFalse();
	}

	private static long daysLeft(JsonNode issued) {
		return Math.round(Duration.between(LocalDateTime.now(), LocalDateTime.parse(issued.get("expiresAt").asString()))
			.toMinutes() / 1440.0);
	}

	private void fromAddress(String address, String token, int status) throws Exception {
		perform(MockMvcRequestBuilders.request(HttpMethod.POST, URI.create("/api/checks/run"))
			.header("Authorization", "Bearer " + token)
			.with(request -> {
				request.setRemoteAddr(address);
				return request;
			}), status);
	}

	private JsonNode issue(String username, String name) throws Exception {
		return send(username, "POST", "/api/tokens", Map.of("name", name), 201);
	}

	private MockHttpServletResponse withToken(String token, String method, String path, int status) throws Exception {
		return perform(MockMvcRequestBuilders.request(HttpMethod.valueOf(method), URI.create(path))
			.header("Authorization", "Bearer " + token), status);
	}

	private JsonNode send(String username, String method, String path, Object body, int status) throws Exception {
		return json.readTree(call(username, method, path, body, status).getContentAsString());
	}

	private MockHttpServletResponse call(String username, String method, String path, Object body, int status)
			throws Exception {
		var request = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), URI.create(path))
			.with(user(accounts.loadUserByUsername(username)))
			.with(csrf());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
		}
		return perform(request, status);
	}

	private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, int status) throws Exception {
		MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
		return response;
	}

}
