package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MariaDB를 연결한 팀이 등록, 측정, 수정안, 샌드박스 검증, 진단을 쓸 수 있는지 실제 DB로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
// 컨텍스트를 남겨 두면 테스트의 도구 DB 연결이 MySQL의 한도를 넘는다
@DirtiesContext
class MariaDbTests {

	private static final GenericContainer<?> MARIA = maria().withCommand("--performance-schema=ON");

	private static final String ADMIN = "maria-admin";

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MARIA.start();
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

	private long team;

	@BeforeAll
	void connect() throws Exception {
		prepare(MARIA);
		team = send("admin", "POST", "/api/teams", Map.of("name", "마리아"), 201).get("id").asLong();
		send("admin", "POST", "/api/users",
				Map.of("username", ADMIN, "password", "temporary-pw-1", "role", "ADMIN", "teamId", team), 201);
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = ?").param(ADMIN).update();
		send("admin", "PUT", "/api/teams/" + team + "/connection", connection(MARIA), 200);
	}

	@Test
	void indexSuggestionIsVerifiedInTemporaryDatabase() throws Exception {
		long query = register("상태별 주문", "SELECT id, amount FROM orders WHERE status = ? ORDER BY created_at DESC LIMIT 5",
				List.of("WAIT"));
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsReturned").asLong()).isEqualTo(5);
		assertThat(baseline.get("rowsExamined").asLong()).isGreaterThanOrEqualTo(400);
		assertThat(baseline.get("analyzeTree").asString()).contains("r_rows");

		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString()).contains("status", "created_at");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThanOrEqualTo(12);
		assertThat(verification.get("indexSizeBytes").asLong()).isPositive();
		assertThat(verification.get("writeAfterMs").asDouble()).isPositive();
		assertThat(sql(MARIA, "SHOW DATABASES LIKE 'sandbox%'")).isEmpty();
	}

	@Test
	void rewriteIsVerifiedWithSameResult() throws Exception {
		long query = register("하루치", "SELECT id FROM orders WHERE DATE_FORMAT(created_at, '%Y-%m-%d') = '2026-01-03'", List.of());
		send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("rewrittenSql").asString()).contains("created_at >= '2026-01-03");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.get("resultEquivalent").asBoolean()).isTrue();
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThan(2000);
	}

	@Test
	void unionIsMeasured() throws Exception {
		long query = register("합치기", "SELECT id FROM users WHERE id < 3 UNION SELECT id FROM orders WHERE id < 3", List.of());
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsExamined").asLong()).isEqualTo(4);
		assertThat(baseline.toString()).contains("union");
	}

	/** MySQL과 달리 파생 테이블을 만들며 읽은 행도 세므로, 행 수를 비교할 수 있다. */
	@Test
	void derivedTableRowsAreCounted() throws Exception {
		long query = register("파생 테이블", "SELECT t.user_id FROM (SELECT user_id, COUNT(*) c FROM orders GROUP BY user_id) t WHERE t.c > 1 LIMIT 3",
				List.of());
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsPartial").asBoolean()).as(baseline.toString()).isFalse();
		assertThat(baseline.get("rowsExamined").asLong()).isGreaterThanOrEqualTo(60000);
	}

	/** MariaDB는 인덱스를 INVISIBLE이 아니라 IGNORED로 숨긴다. */
	@Test
	void hiddenIndexUsesIgnoredSyntax() throws Exception {
		register("기간 조회", "SELECT count(*) FROM orders WHERE created_at < '2026-01-02'", List.of());
		sql(MARIA, "ALTER TABLE users ALTER INDEX idx_users_email IGNORED");
		try {
			assertThat(send(ADMIN, "GET", "/api/schema/indexes", null, 200).toString())
				.contains("ALTER INDEX `idx_users_email` NOT IGNORED")
				.doesNotContain("VISIBLE");
		}
		finally {
			sql(MARIA, "ALTER TABLE users ALTER INDEX idx_users_email NOT IGNORED");
		}
		for (String ddl : List.of("ALTER TABLE orders ALTER INDEX idx_orders_created IGNORED",
				"ALTER TABLE orders ALTER INDEX idx_orders_created INVISIBLE")) {
			JsonNode experiment = send(ADMIN, "POST", "/api/experiments/ddl", Map.of("ddl", ddl), 202);
			JsonNode done = await("/api/experiments/" + experiment.get("id").asLong());
			assertThat(done.get("status").asString()).as(done.toString()).isEqualTo("DONE");
			assertThat(done.get("ddl").asString()).endsWith("IGNORED");
		}
		JsonNode growth = send(ADMIN, "POST", "/api/experiments/growth", Map.of("factor", 2), 202);
		JsonNode grown = await("/api/experiments/" + growth.get("id").asLong());
		assertThat(grown.get("status").asString()).as(grown.toString()).isEqualTo("DONE");
	}

	@Test
	void databaseDiagnosisReadsStatementsAndSchema() throws Exception {
		sql(MARIA, "TRUNCATE performance_schema.events_statements_summary_by_digest");
		sql(MARIA, "SELECT id FROM orders WHERE amount = 5");
		JsonNode report = send(ADMIN, "POST", "/api/diagnoses/database", null, 200).get("report");
		assertThat(report.get("tables").asInt()).isEqualTo(2);
		assertThat(report.get("unsupported").asInt()).as(report.toString()).isZero();
		assertThat(report.get("findings").toString()).contains("amount", "실행 통계");
		assertThat(send(ADMIN, "GET", "/api/schema/index-usage", null, 200).get("unavailable").isNull()).isTrue();
	}

	@Test
	void slowLogOfMariaDbIsRead() throws Exception {
		String log = """
				# Time: 261227  2:28:47
				# User@Host: app[app] @ localhost []
				# Thread_id: 12  Schema: shop  QC_hit: No
				# Query_time: 0.017627  Lock_time: 0.000134  Rows_sent: 1  Rows_examined: 60000
				# Rows_affected: 0  Bytes_sent: 70
				use shop;
				SET timestamp=1798338527;
				select count(*) from orders where amount=5;
				""";
		MockHttpServletResponse response = mvc
			.perform(MockMvcRequestBuilders.post("/api/slow-log")
				.with(user(accounts.loadUserByUsername(ADMIN)))
				.with(csrf())
				.contentType(MediaType.APPLICATION_OCTET_STREAM)
				.content(log))
			.andReturn()
			.getResponse();
		assertThat(response.getContentAsString()).contains("\"avgRows\":60000").contains("from orders where amount=");
	}

	/** 역할과 PUBLIC으로 받은 쓰기 권한도 과한 권한이다. */
	@Test
	void excessivePrivilegesAreRejected() throws Exception {
		assertThat(rejected("root", "root")).contains("권한이 과합니다");
		sql(MARIA, "CREATE ROLE writer; CREATE ROLE writer_child; GRANT INSERT ON shop.* TO writer_child; GRANT writer_child TO writer; "
				+ "CREATE USER by_role@'%' IDENTIFIED BY 'pw'; GRANT SELECT ON shop.* TO by_role@'%'; GRANT writer TO by_role@'%'");
		assertThat(rejected("by_role", "pw")).contains("권한이 과합니다", "INSERT");
		sql(MARIA, "GRANT DELETE ON shop.* TO PUBLIC");
		try {
			assertThat(rejected("qs_read", "read-pw")).contains("권한이 과합니다", "DELETE");
		}
		finally {
			sql(MARIA, "REVOKE DELETE ON shop.* FROM PUBLIC");
		}
	}

	/** MariaDB의 기본값은 performance_schema=OFF다. 측정은 되고, 실행 통계는 못 읽는다고 알린다. */
	@Test
	void worksWithoutPerformanceSchema() throws Exception {
		try (GenericContainer<?> plain = maria()) {
			plain.start();
			prepare(plain);
			send("admin", "PUT", "/api/teams/" + team + "/connection", connection(plain), 200);
			try {
				long query = register("성능 스키마 없이", "SELECT id FROM orders WHERE amount = 7", List.of());
				send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
				assertThat(verify(suggestions(query).get(0)).get("status").asString()).isEqualTo("VERIFIED");
				assertThat(send(ADMIN, "POST", "/api/diagnoses/database", null, 200).toString()).contains("performance_schema=ON");
				assertThat(send(ADMIN, "GET", "/api/schema/index-usage", null, 200).get("unavailable").asString())
					.contains("performance_schema");
			}
			finally {
				send("admin", "PUT", "/api/teams/" + team + "/connection", connection(MARIA), 200);
			}
		}
	}

	private static GenericContainer<?> maria() {
		return new GenericContainer<>("mariadb:11.8").withExposedPorts(3306)
			.withEnv("MARIADB_ROOT_PASSWORD", "root")
			.withEnv("MARIADB_DATABASE", "shop")
			.waitingFor(Wait.forSuccessfulCommand("healthcheck.sh --connect --innodb_initialized"));
	}

	private static void prepare(GenericContainer<?> container) throws Exception {
		sql(container, """
				CREATE TABLE users (id bigint AUTO_INCREMENT PRIMARY KEY, email varchar(100) NOT NULL, KEY idx_users_email (email));
				CREATE TABLE orders (id bigint AUTO_INCREMENT PRIMARY KEY, user_id bigint NOT NULL, status varchar(10) NOT NULL,
				  amount int NOT NULL, created_at datetime NOT NULL, day int AS (amount % 7) STORED,
				  KEY idx_orders_user (user_id), KEY idx_orders_created (created_at));
				INSERT INTO users (email) SELECT CONCAT('user', seq, '@example.com') FROM seq_1_to_5000;
				INSERT INTO orders (user_id, status, amount, created_at)
				  SELECT 1 + seq % 5000, IF(seq % 100 = 0, 'WAIT', 'DONE'), seq, TIMESTAMP '2026-01-01 00:00:00' + INTERVAL seq MINUTE FROM seq_1_to_60000;
				ANALYZE TABLE users, orders;
				CREATE USER qs_read@'%' IDENTIFIED BY 'read-pw'; CREATE USER qs_box@'%' IDENTIFIED BY 'box-pw';
				GRANT SELECT ON shop.* TO qs_read@'%'; GRANT SELECT ON shop.* TO qs_box@'%';
				GRANT ALL PRIVILEGES ON `sandbox\\_%`.* TO qs_box@'%';
				GRANT SELECT ON performance_schema.events_statements_summary_by_digest TO qs_read@'%';
				GRANT SELECT ON performance_schema.table_io_waits_summary_by_index_usage TO qs_read@'%';""");
	}

	private static Map<String, Object> connection(GenericContainer<?> container) {
		return Map.of("host", container.getHost(), "port", container.getMappedPort(3306), "schema", "shop", "targetUsername",
				"qs_read", "targetPassword", "read-pw", "sandboxUsername", "qs_box", "sandboxPassword", "box-pw", "insecureTransport", true);
	}

	private String rejected(String target, String password) throws Exception {
		Map<String, Object> body = new HashMap<>(connection(MARIA));
		body.putAll(Map.of("targetUsername", target, "targetPassword", password));
		return send("admin", "PUT", "/api/teams/" + team + "/connection", body, 400).toString();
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

	private static String sql(GenericContainer<?> container, String sql) throws Exception {
		var result = container.execInContainer("mariadb", "-uroot", "-proot", "-N", "shop", "-e", sql);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStderr());
		}
		return result.getStdout().strip();
	}

}
