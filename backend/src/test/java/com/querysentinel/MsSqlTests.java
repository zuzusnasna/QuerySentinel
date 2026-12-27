package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.testcontainers.images.builder.Transferable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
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

/** SQL Server를 연결한 팀이 등록, 측정, 인덱스 제안, 샌드박스 검증, 진단을 쓸 수 있는지 실제 DB로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
// 컨텍스트를 남겨 두면 테스트의 도구 DB 연결이 MySQL의 한도를 넘는다
@DirtiesContext
// CI는 이 DB의 이미지를 받거나 약관에 동의하지 않는다(GitHub Actions는 CI=true)
@DisabledIfEnvironmentVariable(named = "CI", matches = "true")
class MsSqlTests {

	private static final TestCertificate CERTIFICATE = new TestCertificate();

	private static final String SA = "Sa-pw-12345";

	/** ACCEPT_EULA는 개발·시험용 Developer 판의 약관 동의다. */
	private static final GenericContainer<?> MSSQL = new GenericContainer<>("mcr.microsoft.com/mssql/server:2022-latest")
		.withExposedPorts(1433)
		.withEnv("ACCEPT_EULA", "Y")
		.withEnv("MSSQL_PID", "Developer")
		.withEnv("MSSQL_SA_PASSWORD", SA)
		.withCopyToContainer(Transferable.of(CERTIFICATE.certificatePem(), 0444), "/var/opt/qs-cert.pem")
		.withCopyToContainer(Transferable.of(CERTIFICATE.keyPem(), 0444), "/var/opt/qs-key.pem")
		.withCopyToContainer(Transferable.of(
				"[network]\ntlscert = /var/opt/qs-cert.pem\ntlskey = /var/opt/qs-key.pem\nforceencryption = 1\n", 0666),
				"/var/opt/mssql/mssql.conf")
		.waitingFor(Wait.forLogMessage(".*Recovery is complete.*", 1));

	private static final String ADMIN = "mssql-admin";

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MSSQL.start();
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

	@AfterAll
	void forgetCertificate() {
		TestCertificate.distrust();
	}

	@BeforeAll
	void connect() throws Exception {
		CERTIFICATE.trust();
		sql("master", """
				CREATE DATABASE shop;
				CREATE LOGIN qs_read WITH PASSWORD = 'Read-pw-12345';
				CREATE LOGIN qs_box WITH PASSWORD = 'Box-pw-12345';
				GRANT CREATE ANY DATABASE TO qs_box;""");
		sql("shop", """
				CREATE TABLE users (id bigint IDENTITY PRIMARY KEY, email varchar(100) NOT NULL);
				CREATE TABLE orders (id bigint IDENTITY PRIMARY KEY, user_id bigint NOT NULL REFERENCES users (id),
				  status varchar(10) NOT NULL, amount int NOT NULL, created_at datetime2 NOT NULL, day AS (amount % 7));
				INSERT INTO users (email) SELECT TOP 5000 CONCAT('user', ROW_NUMBER() OVER (ORDER BY (SELECT 1)), '@example.com')
				  FROM sys.all_objects a CROSS JOIN sys.all_objects b;
				INSERT INTO orders (user_id, status, amount, created_at)
				  SELECT 1 + n % 5000, IIF(n % 100 = 0, 'WAIT', 'DONE'), n, DATEADD(minute, n, '2026-01-01')
				  FROM (SELECT TOP 60000 ROW_NUMBER() OVER (ORDER BY (SELECT 1)) n FROM sys.all_objects a CROSS JOIN sys.all_objects b) x;
				CREATE INDEX idx_orders_created ON orders (created_at) INCLUDE (amount);
				CREATE USER qs_read FOR LOGIN qs_read; GRANT SELECT ON SCHEMA::dbo TO qs_read; GRANT SHOWPLAN TO qs_read;
				CREATE USER qs_box FOR LOGIN qs_box; GRANT SELECT ON SCHEMA::dbo TO qs_box; GRANT SHOWPLAN TO qs_box;""");
		team = send("admin", "POST", "/api/teams", Map.of("name", "에스큐엘서버"), 201).get("id").asLong();
		send("admin", "POST", "/api/users",
				Map.of("username", ADMIN, "password", "temporary-pw-1", "role", "ADMIN", "teamId", team), 201);
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = ?").param(ADMIN).update();
		JsonNode connected = send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 200);
		assertThat(connected.at("/connection/engine").asString()).isEqualTo("SQLSERVER");
	}

	private static Map<String, Object> connection() {
		return Map.of("engine", "SQLSERVER", "database", "shop", "host", MSSQL.getHost(), "port", MSSQL.getMappedPort(1433),
				"schema", "dbo", "targetUsername", "qs_read", "targetPassword", "Read-pw-12345", "sandboxUsername", "qs_box",
				"sandboxPassword", "Box-pw-12345");
	}

	/** 기본은 인증서와 호스트 이름을 확인한다. 확인을 끄는 것은 연결 설정에서 골라야 한다. */
	@Test
	void serverCertificateIsVerifiedUnlessRelaxed() throws Exception {
		Map<String, Object> wrongName = new HashMap<>(connection());
		wrongName.put("host", "127.0.0.1");
		assertThat(send("admin", "PUT", "/api/teams/" + team + "/connection", wrongName, 400).toString()).contains("DB에 연결할 수 없습니다");
		TestCertificate.distrust();
		try {
			assertThat(send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 400).toString())
				.contains("certification path");
			Map<String, Object> relaxed = new HashMap<>(connection());
			relaxed.put("insecureTransport", true);
			JsonNode connected = send("admin", "PUT", "/api/teams/" + team + "/connection", relaxed, 200);
			assertThat(connected.at("/connection/insecureTransport").asBoolean()).isTrue();
		}
		finally {
			CERTIFICATE.trust();
			send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 200);
		}
	}

	@Test
	void indexSuggestionIsVerifiedInTemporaryDatabase() throws Exception {
		long query = register("사용자별 주문", "SELECT TOP 5 [id], [amount] FROM [orders] WHERE user_id = ? ORDER BY created_at DESC",
				List.of(42));
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsReturned").asLong()).isEqualTo(5);
		assertThat(baseline.get("rowsExamined").asLong()).isGreaterThanOrEqualTo(60000);
		assertThat(baseline.get("analyzeTree").asString()).contains("Scan");

		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString()).startsWith("CREATE INDEX [").contains("[user_id]");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThanOrEqualTo(30);
		assertThat(verification.get("indexSizeBytes").asLong()).isPositive();
		assertThat(verification.get("writeAfterMs").asDouble()).isPositive();
		assertThat(sql("master", "SET NOCOUNT ON; SELECT COUNT(*) FROM sys.databases WHERE name LIKE 'sandbox%'")).isEqualTo("0");
	}

	/** 결과가 같은지 비교할 수 없어 SQL Server에는 재작성을 내지 않는다. */
	@Test
	void rewritesAreNotOffered() throws Exception {
		long query = register("하루치", "SELECT id FROM orders WHERE CONVERT(date, created_at) = N'2026-01-03'", List.of());
		send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(send(ADMIN, "POST", "/api/queries/" + query + "/suggestions", null, 200).toString())
			.doesNotContain("\"type\":\"REWRITE\"");
	}

	@Test
	void databaseDiagnosisReadsSchemaAndWatchedQueries() throws Exception {
		register("금액 검색", "SELECT id FROM orders WHERE amount = 5", List.of());
		JsonNode report = send(ADMIN, "POST", "/api/diagnoses/database", null, 200).get("report");
		assertThat(report.get("tables").asInt()).isEqualTo(2);
		assertThat(report.get("unsupported").asInt()).as(report.toString()).isZero();
		assertThat(report.get("findings").toString()).contains("CREATE INDEX [", "[amount]");
		assertThat(report.toString()).contains("SQL Server의 실행 통계");
	}

	@Test
	void unsupportedFeaturesSaySo() throws Exception {
		assertThat(send(ADMIN, "GET", "/api/schema/indexes", null, 200).toString()).contains("PRIMARY", "idx_orders_created");
		assertThat(send(ADMIN, "GET", "/api/schema/index-usage", null, 200).get("unavailable").asString()).contains("SQL Server");
		assertThat(send(ADMIN, "POST", "/api/experiments/ddl", Map.of("ddl", "DROP INDEX x ON orders"), 400).toString())
			.contains("SQL Server");
		assertThat(send(ADMIN, "POST", "/api/experiments/growth", Map.of("factor", 2), 400).toString()).contains("SQL Server");
	}

	@Test
	void unsafeStatementsAreRejected() throws Exception {
		for (String sql : List.of("SELECT id FROM orders DELETE FROM orders", "SELECT id FROM orders WAITFOR DELAY '0:0:5'",
				"SELECT id FROM orders WHERE status = '\\' DROP TABLE orders --'", "SELECT * FROM OPENROWSET('x', 'y', 'z')",
				"SELECT NEXT VALUE FOR s FROM orders", "SELECT id INTO copy FROM orders",
				"SELECT id FROM orders WITH (TABLOCKX)", "SELECT id FROM orders EXEC sp_who")) {
			send(ADMIN, "POST", "/api/queries", Map.of("name", "차단 " + sql.hashCode(), "sql", sql), 400);
		}
	}

	@Test
	void excessivePrivilegesAreRejected() throws Exception {
		assertThat(rejected("sa", SA)).contains("권한이 과합니다");
		sql("master", "CREATE LOGIN qs_writer WITH PASSWORD = 'Writer-pw-12345'");
		sql("shop", "CREATE USER qs_writer FOR LOGIN qs_writer; GRANT SELECT ON SCHEMA::dbo TO qs_writer; "
				+ "GRANT SHOWPLAN TO qs_writer; GRANT UPDATE ON orders TO qs_writer");
		assertThat(rejected("qs_writer", "Writer-pw-12345")).contains("권한이 과합니다", "orders");
	}

	private String rejected(String target, String password) throws Exception {
		Map<String, Object> body = new HashMap<>(connection());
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

	private static String sql(String database, String sql) throws Exception {
		var result = MSSQL.execInContainer("/opt/mssql-tools18/bin/sqlcmd", "-S", "localhost", "-U", "sa", "-P", SA, "-C", "-b",
				"-h", "-1", "-W", "-d", database, "-Q", sql);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStdout() + result.getStderr());
		}
		return result.getStdout().strip();
	}

}
