package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** QS_TARGET_URL을 비워 두면 기본 팀도 연결 없이 시작하고, 팀 화면에서 연결할 수 있는지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
class DefaultTeamConnectionTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.target.url", () -> "");
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Autowired
	JdbcClient jdbc;

	/** 도구 DB는 다른 테스트와 함께 쓴다 */
	@AfterEach
	void disconnect() {
		jdbc.sql("UPDATE team SET host = NULL WHERE id = 1").update();
	}

	@Test
	void defaultTeamStartsWithoutDatabaseAndConnectsLikeAnyTeam() throws Exception {
		assertThat(send("GET", "/api/health/dependencies", null, 200).toString())
			.isEqualTo("{\"tool\":\"UP\",\"target\":\"NOT_SET\",\"sandbox\":\"NOT_SET\"}");
		assertThat(send("GET", "/api/teams", null, 200).get(0).get("serverDatabase").asBoolean()).isFalse();
		Map<String, Object> query = Map.of("name", "default team", "sql", "SELECT id FROM orders WHERE id = 1", "params", List.of());
		assertThat(send("POST", "/api/queries", query, 409).get("detail").asString()).contains("연결된 DB가 없습니다");

		send("PUT", "/api/teams/1/connection", Map.of("host", MySqlContainers.sandboxHost(), "port", MySqlContainers.sandboxPort(),
				"schema", "sample", "targetUsername", "qs_target", "targetPassword", "target'pw", "sandboxUsername", "qs_sandbox",
				"sandboxPassword", "sandbox"), 200);

		assertThat(send("GET", "/api/health/dependencies", null, 200).toString())
			.isEqualTo("{\"tool\":\"UP\",\"target\":\"UP\",\"sandbox\":\"UP\"}");
		long id = send("POST", "/api/queries", query, 201).get("id").asLong();
		send("DELETE", "/api/queries/" + id, null, 204);
		// 웹훅은 도구 DB가 끊겨도 알려야 해서 계속 환경변수로 정한다
		send("PUT", "/api/teams/1/alert", Map.of("webhookUrl", "https://hooks.example.com/x"), 409);
	}

	private JsonNode send(String method, String path, Object body, int status) throws Exception {
		var request = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), URI.create(path))
			.with(user(accounts.loadUserByUsername("admin")))
			.with(csrf());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
		}
		var response = mvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(method + " " + path + " " + response.getContentAsString()).isEqualTo(status);
		return json.readTree(response.getContentAsString());
	}

}
