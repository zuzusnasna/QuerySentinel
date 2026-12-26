package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PostgreSQL을 연결한 팀이 등록, 측정, 수정안, 샌드박스 검증, 진단을 모두 쓸 수 있는지 실제 DB로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
class PostgresTests {

	private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:17.6").withExposedPorts(5432)
		.withEnv("POSTGRES_PASSWORD", "root")
		.withEnv("POSTGRES_DB", "shop")
		.withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements")
		.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2));

	private static final String ADMIN = "pg-admin";

	private static final List<String> QUESTIONS = new CopyOnWriteArrayList<>();

	/** 가짜 Ollama가 차례로 돌려줄 답. 비면 고칠 방법이 없다고 한다. */
	private static final Queue<Map<String, String>> ANSWERS = new ConcurrentLinkedQueue<>();

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		POSTGRES.start();
		MySqlContainers.register(registry);
		HttpServer ollama = startOllama();
		registry.add("querysentinel.llm.enabled", () -> true);
		registry.add("querysentinel.llm.url", () -> "http://127.0.0.1:" + ollama.getAddress().getPort());
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Autowired
	JdbcClient jdbc;

	private long team;

	@BeforeAll
	void connect() throws Exception {
		psql("""
				CREATE EXTENSION pg_stat_statements;
				CREATE TABLE users (id bigserial PRIMARY KEY, email varchar(100) NOT NULL, active boolean NOT NULL DEFAULT true);
				CREATE TABLE orders (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, user_id bigint NOT NULL REFERENCES users (id),
				  status text NOT NULL, "order" int NOT NULL, meta jsonb, created_at timestamptz NOT NULL,
				  day int GENERATED ALWAYS AS (("order" % 7)) STORED);
				INSERT INTO users (email) SELECT 'user' || i || '@example.com' FROM generate_series(1, 5000) i;
				INSERT INTO orders (user_id, status, "order", meta, created_at)
				  SELECT 1 + i % 5000, CASE WHEN i % 100 = 0 THEN 'WAIT' ELSE 'DONE' END, i, '{"a": 1}', timestamptz '2026-01-01' + i * interval '1 minute'
				  FROM generate_series(1, 60000) i;
				CREATE INDEX idx_orders_created ON orders (created_at);
				CREATE INDEX idx_wait ON orders (status) WHERE status = 'WAIT';
				CREATE ROLE qs_read LOGIN PASSWORD 'read-pw'; CREATE ROLE qs_box LOGIN PASSWORD 'box-pw';
				GRANT SELECT ON ALL TABLES IN SCHEMA public TO qs_read, qs_box;
				GRANT pg_read_all_stats TO qs_read; GRANT CREATE ON DATABASE shop TO qs_box;
				ANALYZE;""");
		team = send("admin", "POST", "/api/teams", Map.of("name", "포스트그레스"), 201).get("id").asLong();
		send("admin", "POST", "/api/users",
				Map.of("username", ADMIN, "password", "temporary-pw-1", "role", "ADMIN", "teamId", team), 201);
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = ?").param(ADMIN).update();
		JsonNode connected = send("admin", "PUT", "/api/teams/" + team + "/connection", connection("shop"), 200);
		assertThat(connected.at("/connection/engine").asString()).isEqualTo("POSTGRES");
	}

	private static Map<String, Object> connection(String database) {
		return Map.of("engine", "POSTGRES", "database", database, "host", POSTGRES.getHost(), "port", POSTGRES.getMappedPort(5432),
				"schema", "public", "targetUsername", "qs_read", "targetPassword", "read-pw", "sandboxUsername", "qs_box",
				"sandboxPassword", "box-pw");
	}

	@Test
	void indexSuggestionIsVerifiedInTemporarySchema() throws Exception {
		long query = register("사용자별 주문", "SELECT o.id, o.\"order\" FROM orders o WHERE o.user_id = ? ORDER BY o.created_at DESC LIMIT 5",
				List.of(42));
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsReturned").asLong()).isEqualTo(5);
		assertThat(baseline.get("analyzeTree").asString()).contains("Scan");

		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString())
			.isEqualTo("CREATE INDEX \"idx_orders_user_id_created_at\" ON \"orders\" (\"user_id\", \"created_at\")");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThanOrEqualTo(12);
		assertThat(verification.get("indexSizeBytes").asLong()).isPositive();
		assertThat(verification.get("writeAfterMs").asDouble()).isPositive();
		assertThat(verification.at("/report/rollbackDdl").asString()).isEqualTo("DROP INDEX \"idx_orders_user_id_created_at\"");
		assertThat(psql("SELECT count(*) FROM pg_namespace WHERE nspname LIKE 'sandbox%'")).isEqualTo("0");
	}

	@Test
	void castedDateIsRewrittenWithSameResult() throws Exception {
		long query = register("하루치", "SELECT id FROM orders WHERE created_at::date = '2026-01-03'", List.of());
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsExamined").asLong()).isEqualTo(60000);
		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("rewrittenSql").asString()).doesNotContain("::date").contains("created_at >= '2026-01-03 00:00:00'");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.get("resultEquivalent").asBoolean()).isTrue();
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThan(2000);
	}

	@Test
	void prefixSearchUsesPatternOperators() throws Exception {
		long query = register("이메일 검색", "SELECT id FROM users WHERE email LIKE 'user42%'", List.of());
		send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString()).endsWith("(\"email\" text_pattern_ops)");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThan(500);
	}

	@Test
	void orBranchesGetOneIndexEach() throws Exception {
		long query = register("OR 조건", "SELECT id FROM orders WHERE user_id = 7 OR \"order\" = 99", List.of());
		send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString().split(";\n")).hasSize(2).allMatch(each -> each.startsWith("CREATE INDEX"));
		assertThat(verify(suggestion).at("/after/rowsExamined").asLong()).isLessThan(100);
	}

	/** 첫 답은 지금 데이터에서만 결과가 같은 재작성이다. 막고 다시 물어, 다음 답을 실측으로 확인한다. */
	@Test
	void llmAnswerIsCheckedAndVerifiedOnPostgres() throws Exception {
		ANSWERS.add(Map.of("type", "REWRITE", "statement", "SELECT id, \"order\" FROM orders WHERE id = 41 AND \"order\" > 0"));
		ANSWERS.add(Map.of("type", "REWRITE", "statement", "SELECT id, \"order\" FROM \"orders\" WHERE id = 41;"));
		long query = register("숫자를 글자로", "SELECT id, \"order\" FROM orders WHERE btrim(id::text) = '41'", List.of());
		send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		send(ADMIN, "POST", "/api/queries/" + query + "/suggestions", null, 200);
		JsonNode state = await("/api/queries/" + query + "/llm");
		assertThat(state.get("status").asString()).as(state.toString()).isEqualTo("DONE");
		assertThat(QUESTIONS).hasSize(2);
		assertThat(QUESTIONS.get(0)).contains("PostgreSQL", "= '41'");
		assertThat(QUESTIONS.get(1)).contains("경계값");
		JsonNode fix = send(ADMIN, "GET", "/api/queries/" + query + "/suggestions", null, 200).valueStream()
			.filter(each -> each.get("ruleCode").asString().equals("LLM"))
			.findFirst()
			.orElseThrow();
		assertThat(fix.get("rewrittenSql").asString()).isEqualTo("SELECT id, \"order\" FROM \"orders\" WHERE id = 41");
		assertThat(fix.at("/verification/status").asString()).isEqualTo("VERIFIED");
	}

	@Test
	void schemaChangeIsTriedWithPostgresSyntax() throws Exception {
		register("기간 조회", "SELECT count(*) FROM orders WHERE created_at < '2026-01-02'", List.of());
		for (String ddl : List.of("DROP INDEX CONCURRENTLY idx_orders_created",
				"CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_x ON orders USING btree (\"order\");",
				"ALTER TABLE orders ALTER COLUMN \"order\" TYPE bigint")) {
			JsonNode experiment = send(ADMIN, "POST", "/api/experiments/ddl", Map.of("ddl", ddl), 202);
			JsonNode done = await("/api/experiments/" + experiment.get("id").asLong());
			assertThat(done.get("status").asString()).as(ddl + " " + done).isEqualTo(ddl.startsWith("ALTER") ? "FAILED" : "DONE");
		}
		String merge = "CREATE INDEX \"idx_m\" ON \"orders\" (\"created_at\", \"order\");\nDROP INDEX \"idx_orders_created\"";
		JsonNode merged = await("/api/experiments/"
				+ send(ADMIN, "POST", "/api/experiments/ddl", Map.of("ddl", merge), 202).get("id").asLong());
		assertThat(merged.get("status").asString()).as(merged.toString()).isEqualTo("DONE");
		assertThat(merged.get("ddl").asString()).isEqualTo(merge);
		JsonNode growth = send(ADMIN, "POST", "/api/experiments/growth", Map.of("factor", 2), 202);
		assertThat(await("/api/experiments/" + growth.get("id").asLong()).get("status").asString()).isEqualTo("DONE");
	}

	@Test
	void unsafeStatementsAreRejected() throws Exception {
		for (String sql : List.of("SELECT pg_sleep(10) FROM orders", "SELECT \"pg_sleep\"(10) FROM orders",
				"SELECT id FROM orders WHERE status = '\\' ; DROP TABLE orders; --'", "SELECT $$a$$ FROM orders",
				"SELECT E'\\'' FROM orders", "WITH d AS (DELETE FROM orders RETURNING id) SELECT id FROM d",
				"SELECT nextval('orders_id_seq') FROM orders", "SELECT id FROM orders FOR NO KEY UPDATE")) {
			send(ADMIN, "POST", "/api/queries", Map.of("name", "차단 " + sql.hashCode(), "sql", sql), 400);
		}
		send("admin", "PUT", "/api/teams/" + team + "/connection", connection("no-such-db"), 400);
	}

	/** 과한 권한 계정은 저장하지 않는다. README의 권장 계정은 처음 연결에서 통과한다. */
	@Test
	void excessivePrivilegesAreRejected() throws Exception {
		assertThat(connect("postgres", "root", "postgres", "root")).contains("권한이 과합니다", "postgres");
		psql("CREATE ROLE qs_writer LOGIN PASSWORD 'writer-pw'; GRANT SELECT ON ALL TABLES IN SCHEMA public TO qs_writer");
		try {
			psql("GRANT UPDATE (status) ON orders TO qs_writer");
			assertThat(connect("qs_writer", "writer-pw", "qs_box", "box-pw")).contains("권한이 과합니다", "public.orders");
			psql("REVOKE UPDATE (status) ON orders FROM qs_writer; GRANT pg_write_all_data TO qs_writer");
			assertThat(connect("qs_read", "read-pw", "qs_writer", "writer-pw")).contains("샌드박스", "pg_write_all_data");
		}
		finally {
			psql("DROP OWNED BY qs_writer; DROP ROLE qs_writer");
		}
	}

	private String connect(String target, String targetPassword, String sandbox, String sandboxPassword) throws Exception {
		Map<String, Object> body = new HashMap<>(connection("shop"));
		body.putAll(Map.of("targetUsername", target, "targetPassword", targetPassword, "sandboxUsername", sandbox,
				"sandboxPassword", sandboxPassword));
		return send("admin", "PUT", "/api/teams/" + team + "/connection", body, 400).toString();
	}

	@Test
	void databaseDiagnosisReadsStatementsAndSchema() throws Exception {
		psql("SELECT pg_stat_statements_reset()");
		psql("SELECT 1");
		psql("SELECT current_database()");
		psql("SELECT id FROM public.orders WHERE \"order\" = 5");
		JsonNode report = send(ADMIN, "POST", "/api/diagnoses/database", null, 200).get("report");
		assertThat(report.get("tables").asInt()).isEqualTo(2);
		assertThat(report.get("unsupported").asInt()).as(report.toString()).isZero();
		assertThat(report.get("findings").toString()).contains("CREATE INDEX \\\"idx_orders_order\\\" ON \\\"orders\\\" (\\\"order\\\")")
			.contains("실행 통계");
	}

	@Test
	void indexesScreenListsPrimaryAndPartial() throws Exception {
		assertThat(send(ADMIN, "GET", "/api/schema/indexes", null, 200).toString()).contains("PRIMARY", "idx_wait", "idx_orders_created");
	}

	private long register(String name, String sql, List<Object> params) throws Exception {
		return send(ADMIN, "POST", "/api/queries", Map.of("name", name, "sql", sql, "params", params), 201).get("id").asLong();
	}

	private JsonNode suggestions(long query) throws Exception {
		JsonNode found = send(ADMIN, "POST", "/api/queries/" + query + "/suggestions", null, 200);
		assertThat(found.size()).as("수정안 수").isPositive();
		return found;
	}

	private JsonNode verify(JsonNode suggestion) throws Exception {
		return await("/api/verifications/"
				+ send(ADMIN, "POST", "/api/suggestions/" + suggestion.get("id").asLong() + "/verify", null, 202).get("id").asLong());
	}

	private JsonNode await(String path) throws Exception {
		for (int i = 0; i < 240; i++) {
			JsonNode found = send(ADMIN, "GET", path, null, 200);
			if (!List.of("PENDING", "RUNNING").contains(found.get("status").asString())) {
				return found;
			}
			Thread.sleep(250);
		}
		throw new AssertionError("끝나지 않았습니다: " + path);
	}

	private JsonNode send(String username, String method, String path, Object body, int expected) throws Exception {
		var request = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), path)
			.with(user(accounts.loadUserByUsername(username)))
			.with(csrf());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
		}
		MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
		String text = response.getContentAsString(StandardCharsets.UTF_8);
		assertThat(response.getStatus()).as(method + " " + path + " " + body + " → " + text).isEqualTo(expected);
		return text.isEmpty() ? null : json.readTree(text);
	}

	private static HttpServer startOllama() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/", exchange -> {
				String asked = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				Object reply = Map.of();
				if (exchange.getRequestURI().getPath().equals("/api/chat")) {
					QUESTIONS.add(asked);
					Map<String, String> answer = ANSWERS.poll();
					reply = Map.of("message", Map.of("content", new JsonMapper().writeValueAsString(answer == null ? Map.of("type", "CACHE") : answer)));
				}
				byte[] body = new JsonMapper().writeValueAsBytes(reply);
				exchange.sendResponseHeaders(200, body.length);
				try (var out = exchange.getResponseBody()) {
					out.write(body);
				}
			});
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String psql(String sql) throws Exception {
		var result = POSTGRES.execInContainer("psql", "-U", "postgres", "-d", "shop", "-v", "ON_ERROR_STOP=1", "-Atc", sql);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStderr());
		}
		return result.getStdout().strip();
	}

}
