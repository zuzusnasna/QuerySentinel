package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 가짜 Ollama로 규칙이 고치지 못한 쿼리를 묻는 것부터 샌드박스 검증까지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
class LlmFixTests {

	private static final String FILTER_AFTER_GROUPING = "SELECT user_id, COUNT(*) AS n FROM orders GROUP BY user_id HAVING MAX(user_id) = 5";

	private static final HttpServer OLLAMA = startOllama();

	private static final List<String> QUESTIONS = new CopyOnWriteArrayList<>();

	private static volatile String model;

	/** 차례로 돌려줄 답. 마지막 답은 되풀이한다. */
	private static final List<String> ANSWERS = new CopyOnWriteArrayList<>();

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.llm.enabled", () -> true);
		registry.add("querysentinel.llm.url", () -> "http://127.0.0.1:" + OLLAMA.getAddress().getPort());
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void reset() {
		QUESTIONS.clear();
		ANSWERS.clear();
		model = "{}";
	}

	@AfterEach
	void removeQueries() throws Exception {
		jdbc.sql("DELETE FROM service_setting").update();
		for (JsonNode query : call(MockMvcRequestBuilders.get("/api/queries"))) {
			call(MockMvcRequestBuilders.delete("/api/queries/" + query.get("id").asLong()));
		}
	}

	@Test
	void answerIsVerifiedInSandboxWithoutAnotherRequest() throws Exception {
		answers("REWRITE", "SELECT user_id, COUNT(*) AS n FROM orders WHERE user_id = 5 GROUP BY user_id;");
		long id = measured(FILTER_AFTER_GROUPING);
		assertThat(ask(id).get("status").asString()).isEqualTo("DONE");

		JsonNode fix = fromLlm(id);
		assertThat(fix.get("rewrittenSql").asString()).doesNotEndWith(";");
		assertThat(fix.at("/verification/status").asString()).isEqualTo("VERIFIED");
		assertThat(fix.at("/verification/resultEquivalent").asBoolean()).isTrue();
		assertThat(QUESTIONS).singleElement().asString().contains(FILTER_AFTER_GROUPING, "\"num_ctx\":8192");

		// 같은 답이면 새로 만들지 않고 다시 검증한다
		ask(id);
		assertThat(fromLlm(id).get("id").asLong()).isEqualTo(fix.get("id").asLong());
	}

	@Test
	void rewriteThatChangesResultFailsVerification() throws Exception {
		answers("REWRITE", "SELECT user_id, COUNT(*) AS n FROM orders WHERE user_id = 6 GROUP BY user_id");
		long id = measured(FILTER_AFTER_GROUPING);
		assertThat(ask(id).get("status").asString()).isEqualTo("NO_FIX");
		assertThat(fromLlm(id).at("/verification/status").asString()).isEqualTo("FAILED");
		assertThat(QUESTIONS).hasSize(3);
	}

	@Test
	void failedMeasurementIsSentBackAndNextAnswerIsUsed() throws Exception {
		answers("INDEX", "CREATE INDEX wrong ON orders (status)");
		answers("REWRITE", "SELECT user_id, COUNT(*) AS n FROM orders WHERE user_id = 5 GROUP BY user_id");
		long id = measured(FILTER_AFTER_GROUPING);
		assertThat(ask(id).get("status").asString()).isEqualTo("DONE");
		assertThat(fromLlm(id).at("/verification/status").asString()).isEqualTo("VERIFIED");
		assertThat(QUESTIONS).hasSize(2);
		assertThat(QUESTIONS.get(1)).contains("CREATE INDEX wrong", "was applied to a copy of the database and measured", "Rows read:");
	}

	/** 지금은 음수 금액이 없어 결과가 같지만, 생기면 달라지는 재작성 */
	@Test
	void rewriteThatOnlyMatchesCurrentDataFails() throws Exception {
		answers("REWRITE", "SELECT user_id, COUNT(*) AS n FROM orders WHERE user_id = 5 AND total_amount >= 0 GROUP BY user_id");
		long id = measured(FILTER_AFTER_GROUPING);
		ask(id);
		assertThat(fromLlm(id).at("/verification/status").asString()).isEqualTo("FAILED");
	}

	@Test
	void unsafeAnswerIsRejectedAndNeverRun() throws Exception {
		answers("INDEX", "DROP TABLE orders");
		long id = measured(FILTER_AFTER_GROUPING);
		ask(id);
		JsonNode fix = fromLlm(id);
		assertThat(fix.get("guardStatus").asString()).isEqualTo("REJECTED");
		assertThat(fix.get("verification").isNull()).isTrue();
	}

	@Test
	void llmIsNotAskedWhenRulesHaveFix() throws Exception {
		long id = measured("SELECT id, status FROM orders WHERE DATE(created_at) = '2026-03-15'");
		assertThat(ask(id).get("status").asString()).isEqualTo("NONE");
		assertThat(QUESTIONS).isEmpty();
	}

	@Test
	void queryIsNotSentToCloudModel() throws Exception {
		model = "{\"remote_host\": \"https://ollama.com:443\", \"remote_model\": \"big\"}";
		JsonNode state = ask(measured(FILTER_AFTER_GROUPING));
		assertThat(state.get("status").asString()).isEqualTo("FAILED");
		assertThat(state.get("message").asString()).contains("클라우드");
		assertThat(QUESTIONS).isEmpty();
	}

	@Test
	void brokenOrUselessAnswerIsExplained() throws Exception {
		long id = measured(FILTER_AFTER_GROUPING);
		ANSWERS.add("{\"type\": \"REWR");
		assertThat(ask(id).get("message").asString()).contains("형식");
		ANSWERS.clear();
		answers("CACHE", null);
		assertThat(ask(id).get("status").asString()).isEqualTo("NO_FIX");
		ANSWERS.clear();
		answers("INDEX", "CREATE INDEX again ON orders (id)");
		assertThat(ask(id).get("message").asString()).contains("이미 있는 인덱스");
	}

	@Test
	void switchTurnsAskingOffAndOnWithoutRestart() throws Exception {
		answers("REWRITE", "SELECT user_id, COUNT(*) AS n FROM orders WHERE user_id = 5 GROUP BY user_id");
		long id = measured(FILTER_AFTER_GROUPING);
		try {
			assertThat(send(MockMvcRequestBuilders.put("/api/llm"), Map.of("enabled", false)).get("enabled").asBoolean()).isFalse();
			assertThat(ask(id).get("status").asString()).isEqualTo("OFF");
			assertThat(QUESTIONS).isEmpty();
		}
		finally {
			JsonNode on = send(MockMvcRequestBuilders.put("/api/llm"), Map.of("enabled", true));
			assertThat(on.get("enabled").asBoolean()).isTrue();
			assertThat(on.get("problem").isNull()).isTrue();
		}
		assertThat(ask(id).get("status").asString()).isEqualTo("DONE");
	}

	private void answers(String type, String statement) {
		HashMap<String, Object> body = new HashMap<>(
				Map.of("type", type, "rationale", "이유", "expected_improvement", "예상", "evidence", "type=index"));
		body.put("statement", statement);
		ANSWERS.add(json.writeValueAsString(body));
	}

	private long measured(String sql) throws Exception {
		long id = send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", "llm", "sql", sql, "params", List.of()))
			.get("id")
			.asLong();
		call(MockMvcRequestBuilders.post("/api/queries/" + id + "/baseline"));
		return id;
	}

	/** 다시 분석하고, LLM의 답이 올 때까지 기다린다. */
	private JsonNode ask(long id) throws Exception {
		call(MockMvcRequestBuilders.post("/api/queries/" + id + "/suggestions"));
		return waitWhileRunning(() -> call(MockMvcRequestBuilders.get("/api/queries/" + id + "/llm")), "/status");
	}

	private JsonNode fromLlm(long id) throws Exception {
		return waitWhileRunning(() -> {
			for (JsonNode each : call(MockMvcRequestBuilders.get("/api/queries/" + id + "/suggestions"))) {
				if (each.get("ruleCode").asString().equals("LLM")) {
					return each;
				}
			}
			throw new AssertionError("LLM 수정안이 없습니다.");
		}, "/verification/status");
	}

	private interface Read {

		JsonNode get() throws Exception;

	}

	private static JsonNode waitWhileRunning(Read read, String status) throws Exception {
		for (int i = 0; i < 300; i++) {
			JsonNode node = read.get();
			if (!List.of("PENDING", "RUNNING").contains(node.at(status).asString(""))) {
				return node;
			}
			Thread.sleep(200);
		}
		throw new AssertionError("1분 안에 끝나지 않았습니다.");
	}

	private JsonNode send(MockHttpServletRequestBuilder request, Object body) throws Exception {
		return call(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
	}

	private JsonNode call(MockHttpServletRequestBuilder request) throws Exception {
		var response = mvc.perform(request.with(user(accounts.loadUserByUsername("admin"))).with(csrf())).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isBetween(200, 299);
		return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
	}

	private static HttpServer startOllama() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/api/show", exchange -> respond(exchange, model));
			server.createContext("/api/chat", exchange -> {
				QUESTIONS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
				String answer = ANSWERS.size() > 1 ? ANSWERS.removeFirst() : ANSWERS.getFirst();
				respond(exchange, new JsonMapper().writeValueAsString(Map.of("message", Map.of("content", answer))));
			});
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void respond(HttpExchange exchange, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(200, bytes.length);
		try (var out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

}
