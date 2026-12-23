package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 Ollama에 여러 쿼리를 한꺼번에 묻고 검증까지 확인한다. 몇 분 걸려 QS_REAL_LLM=true일 때만 돈다. */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "QS_REAL_LLM", matches = "true")
class RealLlmTests {

	private static final Map<String, String> EXPECTED = Map.of(
			"SELECT user_id, COUNT(*) AS n FROM orders GROUP BY user_id HAVING user_id = 5", "DONE",
			"SELECT id, status FROM orders WHERE COALESCE(user_id, 0) = 5", "DONE",
			"SELECT id, user_id, status FROM orders ORDER BY RAND() LIMIT 5", "NO_FIX");

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.llm.enabled", () -> true);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Test
	void questionsAskedTogetherAreAnsweredAndVerified() throws Exception {
		Map<Long, String> asked = new LinkedHashMap<>();
		for (String sql : EXPECTED.keySet()) {
			long id = call(MockMvcRequestBuilders.post("/api/queries")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", "real " + asked.size(), "sql", sql, "params", List.of())))).get("id").asLong();
			call(MockMvcRequestBuilders.post("/api/queries/" + id + "/baseline"));
			asked.put(id, sql);
		}
		for (long id : asked.keySet()) {
			call(MockMvcRequestBuilders.post("/api/queries/" + id + "/suggestions"));
		}
		for (Map.Entry<Long, String> each : asked.entrySet()) {
			JsonNode state = finished(each.getKey());
			assertThat(state.get("status").asString()).as(each.getValue() + " " + state).isEqualTo(EXPECTED.get(each.getValue()));
			for (JsonNode fix : call(MockMvcRequestBuilders.get("/api/queries/" + each.getKey() + "/suggestions"))) {
				System.out.println(each.getValue() + " -> " + fix.get("rewrittenSql") + " " + fix.get("ddl") + " " + fix.at("/verification/status"));
				if (fix.get("ruleCode").asString().equals("LLM") && state.get("status").asString().equals("DONE")) {
					assertThat(fix.at("/verification/status").asString()).isEqualTo("VERIFIED");
				}
			}
		}
	}

	private JsonNode finished(long id) throws Exception {
		while (true) {
			JsonNode state = call(MockMvcRequestBuilders.get("/api/queries/" + id + "/llm"));
			if (!List.of("PENDING", "RUNNING").contains(state.get("status").asString())) {
				return state;
			}
			Thread.sleep(1000);
		}
	}

	private JsonNode call(MockHttpServletRequestBuilder request) throws Exception {
		var response = mvc.perform(request.with(user(accounts.loadUserByUsername("admin"))).with(csrf())).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isBetween(200, 299);
		return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
	}

}
