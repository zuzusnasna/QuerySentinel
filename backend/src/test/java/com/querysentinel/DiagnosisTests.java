package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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

/** 연결된 DB와 올린 프로젝트를 실제 MySQL로 진단한다. */
@SpringBootTest
@AutoConfigureMockMvc
class DiagnosisTests {

	private static final String SHOP = """
			CREATE TABLE parcels (id BIGINT PRIMARY KEY, buyer_id BIGINT, state VARCHAR(20), KEY k1 (buyer_id), KEY k2 (buyer_id, state));
			INSERT INTO parcels VALUES (1, 1, 'SECRET-CUSTOMER');
			""";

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

	@Test
	void connectedDatabaseIsReviewedFromItsOwnStatistics() throws Exception {
		MySqlContainers.rootSql("USE sample; SELECT id FROM orders WHERE DATE(created_at) = '2025-03-01' AND status = 'SECRET-VALUE';");

		JsonNode report = send(MockMvcRequestBuilders.post("/api/diagnoses/database"), 200).get("report");
		assertThat(report.get("basis").asString()).isEqualTo("DATABASE");
		assertThat(report.get("tables").asInt()).isGreaterThan(3);
		assertThat(report.toString()).contains("DATE(`created_at`) = ?").doesNotContain("SECRET-VALUE", "GRANT");
		JsonNode finding = finding(report, "FUNCTION_ON_COLUMN");
		assertThat(finding.get("tableRows").asLong()).isPositive();
		assertThat(finding.get("places").get(0).get("stats").get("calls").asLong()).isPositive();

		JsonNode usage = send(MockMvcRequestBuilders.get("/api/schema/index-usage"), 200);
		assertThat(usage.get("unavailable").isNull()).as(usage.toString()).isTrue();
		assertThat(usage.get("caution").asString()).contains("복제본");
		// 감시 쿼리가 없으니 통합 후보가 있다면 두 인덱스 모두 확인되지 않은 것으로 알려야 한다
		for (JsonNode merge : usage.get("merges")) {
			assertThat(merge.get("unchecked")).hasSize(2);
		}
		for (JsonNode index : usage.get("unused")) {
			assertThat(index.at("/cleanup/dropDdl").asString()).startsWith("ALTER TABLE");
		}

		// 권한이 없던 기존 설치에서도 멈추지 않고, 무엇이 더 필요한지 알려준다
		MySqlContainers.rootSql("REVOKE SELECT ON performance_schema.events_statements_summary_by_digest FROM qs_target");
		try {
			JsonNode limited = send(MockMvcRequestBuilders.post("/api/diagnoses/database"), 200).get("report");
			assertThat(limited.get("notes").toString()).contains("GRANT SELECT ON performance_schema.events_statements_summary_by_digest");
		}
		finally {
			MySqlContainers.rootSql("GRANT SELECT ON performance_schema.events_statements_summary_by_digest TO qs_target");
		}
	}

	/** 드라이버와 도구가 보내는 SELECT @@..., SELECT 1처럼 테이블을 읽지 않는 문장은 진단 대상이 아니다. */
	@Test
	void statementsThatReadNoTableAreNotCountedAsUnreadable() throws Exception {
		MySqlContainers.rootSql("TRUNCATE TABLE performance_schema.events_statements_summary_by_digest; "
				+ "USE sample; SELECT 1; SELECT DATABASE(); SELECT @@server_uuid; SELECT id FROM orders WHERE id = 1;");

		JsonNode report = send(MockMvcRequestBuilders.post("/api/diagnoses/database"), 200).get("report");
		assertThat(report.get("unsupported").asInt()).as(report.toString()).isZero();
		assertThat(report.get("queries").asInt()).isPositive();
	}

	@Test
	void projectUsesTheConnectedSchemaWhenItMatches() throws Exception {
		JsonNode report = upload("shop.zip", zip(Map.of("src/OrderDao.java", """
				class OrderDao {
					String a = "SELECT id FROM orders WHERE status = ? ORDER BY total_amount LIMIT 5";
					String b = "SELECT id, total_amount FROM orders WHERE status = ?";
				}
				""", "node_modules/x/index.js", "db.query('SELECT * FROM users')")), 200).get("report");
		assertThat(report.get("basis").asString()).isEqualTo("DATABASE");
		assertThat(report.get("files").asInt()).isEqualTo(1);
		assertThat(report.get("queries").asInt()).isEqualTo(2);
		// 두 쿼리의 인덱스를 하나로 합쳐 권한다
		JsonNode index = finding(report, "MISSING_INDEX");
		assertThat(index.get("ddl").asString()).endsWith("ON `orders` (`status`, `total_amount`)");
		assertThat(index.get("placeCount").asInt()).isEqualTo(2);
		assertThat(index.get("places").get(0).get("source").asString()).isEqualTo("src/OrderDao.java");
	}

	@Test
	void projectWithItsOwnTablesUsesItsDefinitions() throws Exception {
		JsonNode saved = upload("dump.sql", SHOP.getBytes(StandardCharsets.UTF_8), 200);
		JsonNode report = saved.get("report");
		assertThat(report.get("basis").asString()).isEqualTo("PROJECT");
		assertThat(finding(report, "REDUNDANT_INDEX").get("ddl").asString())
			.isEqualTo("ALTER TABLE `parcels` ALTER INDEX `k1` INVISIBLE");
		assertThat(report.toString()).doesNotContain("SECRET-CUSTOMER");
		assertThat(send(MockMvcRequestBuilders.get("/api/diagnoses/" + saved.get("id").asLong()), 200).get("report")).isEqualTo(report);
	}

	@Test
	void unusableUploadsAreExplained() throws Exception {
		assertThat(upload("a.zip", "not a zip".getBytes(StandardCharsets.UTF_8), 400).get("detail").asString()).contains("zip 파일이 아니거나");
		assertThat(upload("a.zip", zip(Map.of("README.md", "hello")), 400).get("detail").asString()).contains("읽을 수 있는 소스");
		assertThat(upload("a.zip", zip(Map.of("A.java", "class A { }")), 400).get("detail").asString()).contains("찾지 못했습니다");
		byte[] cut = zip(Map.of("A.java", "class A { String a = \"SELECT id FROM t\"; }".repeat(200)));
		upload("a.zip", java.util.Arrays.copyOf(cut, 60), 400);
	}

	@Test
	void compressedBombsStopEarly() throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("node_modules/bomb.bin"));
			byte[] zeros = new byte[1024 * 1024];
			for (int i = 0; i < 1100; i++) {
				zip.write(zeros);
			}
		}
		assertThat(upload("bomb.zip", bytes.toByteArray(), 400).get("detail").asString()).contains("너무 큽니다");
	}

	@Test
	void onlyTheLastTwentyAreKept() throws Exception {
		for (int i = 0; i < 22; i++) {
			upload("dump" + i + ".sql", SHOP.getBytes(StandardCharsets.UTF_8), 200);
		}
		JsonNode recent = send(MockMvcRequestBuilders.get("/api/diagnoses"), 200);
		assertThat(recent).hasSize(20);
		assertThat(recent.get(0).get("name").asString()).isEqualTo("dump21.sql");
		assertThat(jdbc.sql("SELECT COUNT(*) FROM diagnosis WHERE team_id = 1").query(Integer.class).single()).isEqualTo(20);
	}

	private static JsonNode finding(JsonNode report, String code) {
		return report.get("findings")
			.valueStream()
			.filter(finding -> finding.get("code").asString().equals(code))
			.findFirst()
			.orElseThrow(() -> new AssertionError(code + " 없음: " + report));
	}

	private static byte[] zip(Map<String, String> files) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (var file : files.entrySet()) {
				zip.putNextEntry(new ZipEntry(file.getKey()));
				zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
			}
		}
		return bytes.toByteArray();
	}

	private JsonNode upload(String name, byte[] content, int status) throws Exception {
		return send(MockMvcRequestBuilders.post("/api/diagnoses/project")
			.queryParam("name", name)
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.content(content), status);
	}

	private JsonNode send(MockHttpServletRequestBuilder request, int status) throws Exception {
		var response = mvc.perform(request.with(user(accounts.loadUserByUsername("admin"))).with(csrf())).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
		return json.readTree(response.getContentAsString());
	}

}
