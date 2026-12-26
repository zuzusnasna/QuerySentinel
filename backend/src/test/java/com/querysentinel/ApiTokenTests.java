package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.net.URI;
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

	@Test
	void onlyManagersIssueTokens() throws Exception {
		call("api-editor", "GET", "/api/tokens", null, 403);
		call("api-editor", "POST", "/api/tokens", Map.of("name", "mine"), 403);
		call("api-admin", "POST", "/api/tokens", Map.of("name", " "), 400);
		call("api-admin", "POST", "/api/tokens", Map.of("name", "x".repeat(31)), 400);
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
