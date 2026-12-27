package com.querysentinel;

import org.testcontainers.images.builder.Transferable;
import org.junit.jupiter.api.AfterAll;
import oracle.security.pki.OracleWallet;
import javax.security.auth.x500.X500Principal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

/** Oracle을 연결한 팀이 등록, 측정, 인덱스 제안, 샌드박스 검증, 진단을 쓸 수 있는지 실제 DB로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
// 컨텍스트를 남겨 두면 테스트의 도구 DB 연결이 MySQL의 한도를 넘는다
@DirtiesContext
// CI는 이 DB의 이미지를 받거나 약관에 동의하지 않는다(GitHub Actions는 CI=true)
@DisabledIfEnvironmentVariable(named = "CI", matches = "true")
class OracleTests {

	/** 서버 지갑에서 만든 인증서. 리스너를 설정할 때 정해진다. */
	private static TestCertificate certificate;

	/** Oracle 무료 사용 약관의 개발·시험용 이미지 */
	private static final GenericContainer<?> ORACLE = new GenericContainer<>("container-registry.oracle.com/database/free:latest-lite")
		.withExposedPorts(1521, 2484)
		.withEnv("ORACLE_PWD", "Sys-pw-12345")
		.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE.*\\n", 1).withStartupTimeout(Duration.ofMinutes(8)));

	private static final String ADMIN = "oracle-admin";

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		ORACLE.start();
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
		listenWithTls();
		certificate.trust();
		sql("""
				CREATE TABLESPACE users DATAFILE '/opt/oracle/oradata/FREE/FREEPDB1/users01.dbf' SIZE 200M AUTOEXTEND ON;
				ALTER DATABASE DEFAULT TABLESPACE users;
				CREATE USER shop IDENTIFIED BY "Shop-pw-12345" QUOTA UNLIMITED ON users;
				CREATE TABLE shop.users_t (id number PRIMARY KEY, email varchar2(100) NOT NULL);
				CREATE TABLE shop.orders (id number GENERATED ALWAYS AS IDENTITY PRIMARY KEY, user_id number NOT NULL,
				  status varchar2(10) NOT NULL, amount number NOT NULL, created_at timestamp NOT NULL);
				INSERT INTO shop.users_t SELECT level, 'user' || level || '@example.com' FROM dual CONNECT BY level <= 5000;
				INSERT INTO shop.orders (user_id, status, amount, created_at)
				  SELECT 1 + MOD(level, 5000), CASE WHEN MOD(level, 100) = 0 THEN 'WAIT' ELSE 'DONE' END, level,
				    TIMESTAMP '2026-01-01 00:00:00' + NUMTODSINTERVAL(level, 'MINUTE') FROM dual CONNECT BY level <= 60000;
				COMMIT;
				CREATE INDEX shop.idx_orders_created ON shop.orders (created_at DESC);
				EXEC DBMS_STATS.GATHER_SCHEMA_STATS('SHOP')
				CREATE USER qs_read IDENTIFIED BY "Read-pw-12345";
				CREATE USER qs_box IDENTIFIED BY "Box-pw-12345" QUOTA UNLIMITED ON users;
				GRANT CREATE SESSION TO qs_read, qs_box, shop;
				GRANT CREATE TABLE TO qs_box;
				GRANT SELECT ON shop.users_t TO qs_read;
				GRANT SELECT ON shop.users_t TO qs_box;
				GRANT SELECT ON shop.orders TO qs_read;
				GRANT SELECT ON shop.orders TO qs_box;
				GRANT SELECT ON v_$session TO qs_read;
				GRANT SELECT ON v_$session TO qs_box;
				GRANT SELECT ON v_$sql_plan_statistics_all TO qs_read;
				GRANT SELECT ON v_$sql_plan_statistics_all TO qs_box;""");
		team = send("admin", "POST", "/api/teams", Map.of("name", "오라클"), 201).get("id").asLong();
		send("admin", "POST", "/api/users",
				Map.of("username", ADMIN, "password", "temporary-pw-1", "role", "ADMIN", "teamId", team), 201);
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = ?").param(ADMIN).update();
		JsonNode connected = send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 200);
		assertThat(connected.at("/connection/engine").asString()).isEqualTo("ORACLE");
	}

	private static Map<String, Object> connection() {
		return Map.of("engine", "ORACLE", "database", "FREEPDB1", "host", ORACLE.getHost(), "port", ORACLE.getMappedPort(2484),
				"schema", "shop", "targetUsername", "qs_read", "targetPassword", "Read-pw-12345", "sandboxUsername", "qs_box",
				"sandboxPassword", "Box-pw-12345");
	}

	/** 기본은 TCPS이고 인증서와 호스트 이름을 확인한다. 암호화 없는 연결은 연결 설정에서 골라야 한다. */
	@Test
	void transportIsEncryptedUnlessRelaxed() throws Exception {
		Map<String, Object> wrongName = new HashMap<>(connection());
		wrongName.put("host", "127.0.0.1");
		assertThat(send("admin", "PUT", "/api/teams/" + team + "/connection", wrongName, 400).toString()).contains("DB에 연결할 수 없습니다");
		Map<String, Object> plain = new HashMap<>(connection());
		plain.put("port", ORACLE.getMappedPort(1521));
		assertThat(send("admin", "PUT", "/api/teams/" + team + "/connection", plain, 400).toString()).contains("DB에 연결할 수 없습니다");
		TestCertificate.distrust();
		try {
			assertThat(send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 400).toString())
				.contains("certification path");
			plain.put("insecureTransport", true);
			JsonNode connected = send("admin", "PUT", "/api/teams/" + team + "/connection", plain, 200);
			assertThat(connected.at("/connection/insecureTransport").asBoolean()).isTrue();
		}
		finally {
			certificate.trust();
			send("admin", "PUT", "/api/teams/" + team + "/connection", connection(), 200);
		}
	}

	/** 컨테이너의 리스너에 TCPS를 더한다. 서버 지갑은 Oracle의 oraclepki로 만든다(테스트 전용 의존성). */
	private static void listenWithTls() throws Exception {
		OracleWallet wallet = new OracleWallet();
		wallet.create("Wallet-pw-12345".toCharArray());
		wallet.createSelfSigned(new X500Principal("CN=localhost"), 2048, 2);
		certificate = new TestCertificate(wallet.getSSLCert(false));
		byte[] sso = wallet.getWalletArray(true).readAllBytes();
		ORACLE.copyFileToContainer(Transferable.of(sso, 0444), "/opt/oracle/qs-wallet/cwallet.sso");
		var result = ORACLE.execInContainer("bash", "-c", """
				set -e
				cd /opt/oracle/oradata/dbconfig/FREE
				WALLET='(SOURCE = (METHOD = FILE) (METHOD_DATA = (DIRECTORY = /opt/oracle/qs-wallet)))'
				sed -i 's/(ADDRESS = (PROTOCOL = TCP)(HOST = 0.0.0.0)(PORT = 1521))/&\\n      (ADDRESS = (PROTOCOL = TCPS)(HOST = 0.0.0.0)(PORT = 2484))/' listener.ora
				for file in listener.ora sqlnet.ora; do
				  printf '\\nWALLET_LOCATION = %s\\nSSL_CLIENT_AUTHENTICATION = FALSE\\n' "$WALLET" >> $file
				done
				lsnrctl stop
				lsnrctl start
				echo 'ALTER SYSTEM REGISTER;' | sqlplus -s / as sysdba
				for i in $(seq 60); do lsnrctl status | grep -qi 'freepdb1' && exit 0; sleep 2; done
				exit 1""");
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStdout() + result.getStderr());
		}
	}

	@Test
	void indexSuggestionIsVerifiedInSandboxSchema() throws Exception {
		long query = register("사용자별 주문",
				"SELECT id, amount FROM \"ORDERS\" WHERE user_id = ? ORDER BY created_at DESC FETCH FIRST 5 ROWS ONLY", List.of(42));
		JsonNode baseline = send(ADMIN, "POST", "/api/queries/" + query + "/baseline", null, 200);
		assertThat(baseline.get("rowsReturned").asLong()).isEqualTo(5);
		assertThat(baseline.get("rowsExamined").asLong()).isGreaterThanOrEqualTo(60000);
		assertThat(baseline.get("analyzeTree").asString()).contains("TABLE ACCESS");

		JsonNode suggestion = suggestions(query).get(0);
		assertThat(suggestion.get("ddl").asString()).startsWith("CREATE INDEX \"IDX_").contains("\"USER_ID\"");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.at("/after/rowsExamined").asLong()).isLessThanOrEqualTo(30);
		assertThat(verification.get("indexSizeBytes").asLong()).isPositive();
		assertThat(verification.get("writeAfterMs").asDouble()).isPositive();
		assertThat(sql("SELECT COUNT(*) FROM dba_tables WHERE owner = 'QS_BOX';")).isEqualTo("0");
	}

	@Test
	void databaseDiagnosisReadsSchemaAndWatchedQueries() throws Exception {
		register("금액 검색", "SELECT id FROM orders WHERE amount = 5", List.of());
		JsonNode report = send(ADMIN, "POST", "/api/diagnoses/database", null, 200).get("report");
		assertThat(report.get("tables").asInt()).isEqualTo(2);
		assertThat(report.get("unsupported").asInt()).as(report.toString()).isZero();
		assertThat(report.get("findings").toString()).contains("CREATE INDEX \\\"", "AMOUNT");
		assertThat(report.toString()).contains("Oracle의 실행 통계");
	}

	@Test
	void unsupportedFeaturesSaySo() throws Exception {
		assertThat(send(ADMIN, "GET", "/api/schema/indexes", null, 200).toString()).contains("PRIMARY", "idx_orders_created");
		assertThat(send(ADMIN, "GET", "/api/schema/index-usage", null, 200).get("unavailable").asString()).contains("Oracle");
		assertThat(send(ADMIN, "POST", "/api/experiments/growth", Map.of("factor", 2), 400).toString()).contains("Oracle");
		for (String sql : List.of("SELECT DBMS_RANDOM.VALUE FROM orders", "SELECT UTL_INADDR.GET_HOST_ADDRESS('x') FROM orders",
				"SELECT id FROM orders FOR UPDATE", "SELECT q'[a]' FROM orders")) {
			send(ADMIN, "POST", "/api/queries", Map.of("name", "차단 " + sql.hashCode(), "sql", sql), 400);
		}
	}

	/** 쓸 수 있는 계정과, 다른 테이블이 있는 샌드박스 계정은 거부한다. 샌드박스의 테이블은 지우지 않는다. */
	@Test
	void unsafeAccountsAreRejected() throws Exception {
		assertThat(rejected("targetUsername", "system", "targetPassword", "Sys-pw-12345")).contains("권한이 과합니다");
		assertThat(rejected("targetUsername", "shop", "targetPassword", "Shop-pw-12345")).contains("권한이 과합니다");
		sql("CREATE TABLE qs_box.keep_me (x number);");
		try {
			assertThat(rejected("targetUsername", "qs_read", "targetPassword", "Read-pw-12345")).contains("KEEP_ME");
			assertThat(sql("SELECT COUNT(*) FROM dba_tables WHERE owner = 'QS_BOX';")).isEqualTo("1");
		}
		finally {
			sql("DROP TABLE qs_box.keep_me PURGE;");
		}
	}

	private String rejected(String userKey, String username, String passwordKey, String password) throws Exception {
		Map<String, Object> body = new HashMap<>(connection());
		body.put(userKey, username);
		body.put(passwordKey, password);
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

	private static String sql(String script) throws Exception {
		String full = "WHENEVER SQLERROR EXIT FAILURE\nSET HEADING OFF FEEDBACK OFF PAGESIZE 0\nALTER SESSION SET CONTAINER = FREEPDB1;\n"
				+ script + "\nEXIT\n";
		var result = ORACLE.execInContainer("bash", "-c", "printf '%s' \"$0\" | sqlplus -s / as sysdba", full);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStdout() + result.getStderr());
		}
		return result.getStdout().strip();
	}

}
