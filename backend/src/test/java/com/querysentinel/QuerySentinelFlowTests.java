package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 MySQL 8.4와 샘플 데이터로 등록부터 샌드박스 검증까지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
class QuerySentinelFlowTests {

	private static final String RECENT_ORDERS = "SELECT id, total_amount, created_at FROM orders WHERE user_id = ? ORDER BY created_at DESC LIMIT 20";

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

	@AfterEach
	void removeQueries() throws Exception {
		for (JsonNode query : get("/api/queries")) {
			call(MockMvcRequestBuilders.delete("/api/queries/" + query.get("id").asLong()), 204);
		}
	}

	@Test
	void droppedIndexIsDetectedAndFixIsVerifiedInSandbox() throws Exception {
		long id = register("recent orders", RECENT_ORDERS, List.of(1234));
		assertThat(state(id)).isEqualTo("NO_BASELINE");
		post("/api/queries/" + id + "/baseline", 200);
		assertThat(state(id)).isEqualTo("NOT_CHECKED");
		assertThat(post("/api/queries/" + id + "/check", 200).get("status").asString()).isEqualTo("OK");

		send(MockMvcRequestBuilders.put("/api/queries/" + id + "/mute"), Map.of("days", 3), 409);
		String appliedPath;
		MySqlContainers.applySampleScript("drop-index");
		try {
			post("/api/checks/run", 200);
			assertThat(state(id)).isEqualTo("FAIL");

			JsonNode comparison = get("/api/queries/" + id + "/comparison");
			assertThat(comparison.at("/baseline/plan/0/key").asString()).isEqualTo("idx_orders_user_created");
			assertThat(comparison.at("/current/plan/0/accessType").asString()).isEqualTo("index");
			assertThat(comparison.at("/current/rowsExamined").asLong()).isGreaterThanOrEqualTo(200_000);
			assertThat(comparison.at("/missingIndexes/0/name").asString()).isEqualTo("idx_orders_user_created");
			assertThat(comparison.at("/check/reasons/0").asString()).contains("조회 행 수");

			assertThat(get("/api/schema/indexes")).filteredOn(table -> table.get("table").asString().equals("orders"))
				.singleElement()
				.satisfies(table -> {
					assertThat(table.at("/missing/0/name").asString()).isEqualTo("idx_orders_user_created");
					assertThat(table.at("/missing/0/queries/0").asString()).isEqualTo("recent orders");
					assertThat(table.at("/queries/0").asString()).isEqualTo("recent orders");
				});

			JsonNode fix = post("/api/queries/" + id + "/suggestions", 200).get(0);
			assertThat(fix.get("ruleCode").asString()).isEqualTo("RESTORE_INDEX");
			assertThat(fix.get("ddl").asString()).isEqualTo(
					"CREATE INDEX `idx_orders_user_created` ON `orders` (`user_id`, `created_at`)");

			appliedPath = "/api/suggestions/" + fix.get("id").asLong() + "/applied";
			assertThat(post(appliedPath, 409).get("detail").asString()).contains("아직 없습니다");

			JsonNode mute = send(MockMvcRequestBuilders.put("/api/queries/" + id + "/mute"), Map.of("days", 3), 200);
			assertThat(mute.get("status").asString()).isEqualTo("FAIL");
			assertThat(get("/api/queries/" + id + "/comparison").at("/mute/by").asString()).isEqualTo("admin");
			call(MockMvcRequestBuilders.delete("/api/queries/" + id + "/mute"), 204);
			assertThat(get("/api/queries/" + id + "/comparison").get("mute").isNull()).isTrue();

			String indexesBefore = MySqlContainers.rootSql("SHOW INDEX FROM sample.orders");
			JsonNode verification = verify(fix);
			assertThat(verification.get("status").asString()).isEqualTo("VERIFIED");
			assertThat(verification.get("rowsImprovementPct").asDouble()).isGreaterThan(99);
			assertThat(verification.at("/after/plan/0/key").asString()).isEqualTo("idx_orders_user_created");
			assertThat(MySqlContainers.rootSql("SHOW INDEX FROM sample.orders")).isEqualTo(indexesBefore);
			assertThat(MySqlContainers.rootSql("SHOW DATABASES LIKE 'sandbox%'")).isEmpty();

			String dataset = call(MockMvcRequestBuilders.get("/api/dataset/export"), 200).getContentAsString();
			assertThat(dataset.lines().map(json::readTree))
				.anySatisfy(row -> assertThat(row.get("ddl").asString()).contains("idx_orders_user_created"));
		}
		finally {
			MySqlContainers.applySampleScript("restore-index");
		}
		JsonNode applied = post(appliedPath, 200).get("applied");
		assertThat(applied.get("rowsImprovementPct").asDouble()).isGreaterThan(99);
		assertThat(get("/api/dashboard/summary").get("fixes")).anySatisfy(fix -> {
			assertThat(fix.get("queryId").asLong()).isEqualTo(id);
			assertThat(fix.get("afterMs").asDouble()).isLessThan(fix.get("beforeMs").asDouble());
		});
		assertThat(applied.get("beforeRows").asLong()).isGreaterThanOrEqualTo(200_000);
		assertThat(post("/api/queries/" + id + "/check", 200).get("status").asString()).isEqualTo("OK");
		assertThat(post("/api/queries/" + id + "/suggestions", 200)).isEmpty();
		// 더는 필요 없는 수정안이 됐어도 적용한 기록은 남는다
		assertThat(get("/api/queries/" + id + "/suggestions")).singleElement().satisfies(kept -> {
			assertThat(kept.get("superseded").asBoolean()).isTrue();
			assertThat(kept.at("/applied/afterRows").asLong()).isLessThan(100);
		});
	}

	@Test
	void rewritesReturnSameResultAndImprove() throws Exception {
		assertRewriteVerified("date function", "SELECT COUNT(*), SUM(total_amount) FROM orders WHERE DATE(created_at) = ?",
				List.of("2026-03-15"), "UNWRAP_CONDITION");
		assertRewriteVerified("implicit cast", "SELECT id, status FROM orders WHERE order_no = ?",
				List.of(20260012345L), "UNWRAP_CONDITION");
		assertRewriteVerified("ignoring case", "SELECT id, name FROM users WHERE LOWER(email) = ?", List.of("user77@example.com"), "UNWRAP_CONDITION");
		assertRewriteVerified("year and month", "SELECT COUNT(*), SUM(total_amount) FROM orders WHERE YEAR(created_at) = ? AND MONTH(created_at) = ?",
				List.of(2026, 3), "UNWRAP_CONDITION");
		assertRewriteVerified("deep offset",
				"SELECT id, order_no, status FROM orders ORDER BY created_at DESC, id DESC LIMIT 20 OFFSET 150000",
				List.of(), "DEFER_OFFSET");
	}

	@Test
	void rewriteThatChangesResultIsFailed() throws Exception {
		// 숫자 비교는 앞의 0을 무시하므로 문자열로 바꾸면 0행이 된다
		MySqlContainers.rootSql("UPDATE sample.orders SET order_no = '020260000001' WHERE id = 1");
		try {
			long id = register("leading zero", "SELECT id FROM orders WHERE order_no = 20260000001", List.of());
			post("/api/queries/" + id + "/baseline", 200);
			JsonNode verification = verify(suggestion(id, "UNWRAP_CONDITION"));
			assertThat(verification.get("status").asString()).isEqualTo("FAILED");
			assertThat(verification.get("resultEquivalent").asBoolean()).isFalse();
		}
		finally {
			MySqlContainers.rootSql("UPDATE sample.orders SET order_no = '20260000001' WHERE id = 1");
		}
	}

	@Test
	void indexFixReportsEffectOnOtherQueriesAndSize() throws Exception {
		long target = register("by status", "SELECT id FROM orders WHERE status = 'PENDING' ORDER BY total_amount LIMIT 5",
				List.of());
		long same = register("count by status", "SELECT COUNT(*) FROM orders WHERE status = 'PENDING'", List.of());
		register("other table", "SELECT id FROM users LIMIT 1", List.of());
		post("/api/queries/" + target + "/baseline", 200);

		JsonNode verification = verify(suggestion(target, "ADD_INDEX"));
		assertThat(verification.get("impacts")).singleElement().satisfies(impact -> {
			assertThat(impact.get("queryId").asLong()).isEqualTo(same);
			assertThat(impact.get("status").asString()).isEqualTo("OK");
			assertThat(impact.get("beforeRows").asLong()).isEqualTo(200_000);
			assertThat(impact.get("afterRows").asLong()).isEqualTo(10_000);
		});
		assertThat(verification.get("indexSizeBytes").asLong()).isGreaterThan(1_000_000);
		assertThat(verification.get("writeBeforeMs").asDouble()).isPositive();
		assertThat(verification.get("writeAfterMs").asDouble()).isPositive();
		assertThat(verification.at("/report/rollbackDdl").asString()).startsWith("ALTER TABLE `orders` DROP INDEX `idx_orders_status");
		assertThat(verification.at("/report/findings").toString()).contains("예상은 약 5행", "정렬 작업이 없어졌습니다");
	}

	@Test
	void indexesOnTwoTablesAreAppliedAndRolledBackTogether() throws Exception {
		long query = register("two tables", "SELECT i.id, i.quantity FROM order_items i JOIN products p ON p.id = i.product_id WHERE p.name = 'none' AND i.quantity = 3",
				List.of());
		post("/api/queries/" + query + "/baseline", 200);
		JsonNode suggestion = suggestion(query, "ADD_INDEXES");
		assertThat(suggestion.get("ddl").asString()).contains("ON `order_items`", ";\n", "ON `products`");
		JsonNode verification = verify(suggestion);
		assertThat(verification.get("status").asString()).as(verification.toString()).isNotIn("FAILED", "SKIPPED");
		assertThat(verification.at("/report/rollbackDdl").asString()).contains("ALTER TABLE `order_items` DROP INDEX", ";\n", "ALTER TABLE `products` DROP INDEX");
		assertThat(verification.get("indexSizeBytes").asLong()).isPositive();
	}

	@Test
	void orAndCorrelatedSubqueryFixesAreVerified() throws Exception {
		long or = register("or", "SELECT id, total_amount FROM orders WHERE order_no = '20260012345' OR total_amount = 1", List.of());
		post("/api/queries/" + or + "/baseline", 200);
		JsonNode merged = verify(suggestion(or, "OR_INDEXES"));
		assertThat(merged.get("status").asString()).as(merged.toString()).isEqualTo("VERIFIED");
		assertThat(merged.get("rowsImprovementPct").asDouble()).isGreaterThan(99);

		long subquery = register("subquery",
				"SELECT p.id, (SELECT COUNT(*) FROM order_items i WHERE i.product_id = p.id AND i.quantity > 1) AS sold, "
						+ "(SELECT MAX(i.unit_price) FROM order_items i WHERE i.product_id = p.id) AS top FROM products p WHERE p.id <= 12",
				List.of());
		post("/api/queries/" + subquery + "/baseline", 200);
		JsonNode joined = verify(suggestion(subquery, "JOIN_SUBQUERY"));
		assertThat(joined.get("status").asString()).as(joined.toString()).isEqualTo("VERIFIED");
		assertThat(joined.get("resultEquivalent").asBoolean()).isTrue();
		assertThat(joined.at("/after/rowsPartial").asBoolean()).isTrue();
		assertThat(joined.get("rowsImprovementPct").isNull()).isTrue();
	}

	@Test
	void slowestParameterSetIsMeasuredAndShown() throws Exception {
		long id = send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", "sets", "sql",
				"SELECT COUNT(*) FROM orders WHERE user_id <= ?", "params", List.of(1), "moreParams", List.of(List.of(15000))),
				201)
			.get("id")
			.asLong();
		post("/api/queries/" + id + "/baseline", 200);
		JsonNode check = post("/api/queries/" + id + "/check", 200);
		assertThat(check.get("variants")).hasSize(2);
		assertThat(check.at("/variants/1/params/0").asInt()).isEqualTo(15000);
		assertThat(get("/api/queries/" + id + "/comparison").at("/baseline/rowsExamined").asLong()).isGreaterThan(100_000);
		assertThat(get("/api/queries/" + id + "/comparison").get("sql").asString()).endsWith("15000");
		assertThat(get("/api/queries/" + id + "/history").at("/0/rowsExamined").asLong()).isGreaterThan(100_000);
		send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", "same", "sql",
				"SELECT id FROM orders WHERE id = ?", "params", List.of(1), "moreParams", List.of(List.of(1))), 400);
	}

	@Test
	void ddlIsTriedInSandboxBeforeItHappens() throws Exception {
		long id = register("recent", RECENT_ORDERS, List.of(1234));
		String before = MySqlContainers.rootSql("SHOW INDEX FROM sample.orders");
		JsonNode result = experiment("ddl", Map.of("ddl", "DROP INDEX idx_orders_user_created ON orders"));
		assertThat(result.get("status").asString()).as(result.toString()).isEqualTo("DONE");
		assertThat(result.at("/impacts/0/queryId").asLong()).isEqualTo(id);
		assertThat(result.at("/impacts/0/status").asString()).isEqualTo("FAIL");
		assertThat(result.at("/impacts/0/reasons").toString()).contains("조회 행 수", "idx_orders_created");
		assertThat(result.get("indexSizeBytes").asLong()).isNegative();
		assertThat(MySqlContainers.rootSql("SHOW INDEX FROM sample.orders")).isEqualTo(before);

		// 인덱스 통합 후보처럼 만들기와 지우기를 한 번에 잰다. 화면은 저장된 문장이 보낸 것과 같은지로 결과를 찾는다
		String merge = "ALTER TABLE `orders` ADD INDEX `idx_merged` (`user_id`, `created_at`, `status`);\n"
				+ "ALTER TABLE `orders` DROP INDEX `idx_orders_user_created`";
		JsonNode merged = experiment("ddl", Map.of("ddl", merge));
		assertThat(merged.get("status").asString()).as(merged.toString()).isEqualTo("DONE");
		assertThat(merged.get("ddl").asString()).isEqualTo(merge);
		assertThat(merged.at("/impacts/0/status").asString()).as(merged.toString()).isEqualTo("OK");
		assertThat(MySqlContainers.rootSql("SHOW INDEX FROM sample.orders")).isEqualTo(before);

		JsonNode broken = experiment("ddl", Map.of("ddl", "ALTER TABLE orders DROP COLUMN total_amount"));
		assertThat(broken.at("/impacts/0/reasons/0").asString()).contains("실행하지 못했습니다", "total_amount");
		JsonNode missing = experiment("ddl", Map.of("ddl", "DROP INDEX no_such_index ON orders"));
		assertThat(missing.get("status").asString()).isEqualTo("FAILED");
		assertThat(MySqlContainers.rootSql("SHOW DATABASES LIKE 'sandbox%'")).isEmpty();

		send(MockMvcRequestBuilders.post("/api/experiments/ddl"), Map.of("ddl", "DROP TABLE orders"), 400);
		// 여러 문장은 모두 허용 목록을 통과하고 같은 테이블이어야 한다
		send(MockMvcRequestBuilders.post("/api/experiments/ddl"), Map.of("ddl", "DROP INDEX a ON users; DROP TABLE orders"), 400);
		send(MockMvcRequestBuilders.post("/api/experiments/ddl"), Map.of("ddl", "DROP INDEX a ON users; DROP INDEX b ON orders"), 400);
		send(MockMvcRequestBuilders.post("/api/experiments/ddl"),
				Map.of("ddl", "DROP INDEX a ON users;DROP INDEX b ON users;DROP INDEX c ON users;DROP INDEX d ON users"), 400);
		send(MockMvcRequestBuilders.post("/api/experiments/ddl"), Map.of("ddl", "DROP INDEX a ON no_such"), 400);
		send(MockMvcRequestBuilders.post("/api/experiments/ddl"), Map.of("ddl", "DROP INDEX a ON users"), 409);
	}

	@Test
	void slowQueryIsNotRepeatedMoreThanNeeded() throws Exception {
		long id = register("slow", "SELECT COUNT(*) FROM products a JOIN products b ON a.price + b.price > ? AND a.name <> b.name", List.of(-1));
		JsonNode baseline = post("/api/queries/" + id + "/baseline", 200);
		double spent = baseline.get("execTimeMs").asDouble() * (baseline.get("sampleCount").asInt() - 1);
		assertThat(spent).isLessThan(4000);
		assertThat(baseline.get("sampleCount").asInt()).isBetween(1, 5);
	}

	@Test
	void growthShowsWhichQueriesSlowDown() throws Exception {
		long stable = register("by id", "SELECT name FROM products WHERE id = 5", List.of());
		long scan = register("scan", "SELECT COUNT(*) FROM products WHERE name LIKE '%9'", List.of());
		JsonNode result = experiment("growth", Map.of("factor", 3));
		assertThat(result.get("status").asString()).as(result.toString()).isEqualTo("DONE");
		for (JsonNode impact : result.get("impacts")) {
			long expected = impact.get("queryId").asLong() == scan ? impact.get("beforeRows").asLong() * 3 : 1;
			assertThat(impact.get("afterRows").asLong()).as(impact.toString()).isEqualTo(expected);
		}
		assertThat(result.get("impacts")).hasSize(2).anyMatch(impact -> impact.get("queryId").asLong() == stable);
		send(MockMvcRequestBuilders.post("/api/experiments/growth"), Map.of("factor", 100), 400);
	}

	private JsonNode experiment(String kind, Object body) throws Exception {
		long id = send(MockMvcRequestBuilders.post("/api/experiments/" + kind), body, 202).get("id").asLong();
		return await("/api/experiments/" + id);
	}

	@Test
	void historyKeepsChecksInOrder() throws Exception {
		long id = register("history", "SELECT id FROM users WHERE email = 'user1@example.com'", List.of());
		post("/api/queries/" + id + "/baseline", 200);
		post("/api/queries/" + id + "/check", 200);
		post("/api/queries/" + id + "/check", 200);
		JsonNode history = get("/api/queries/" + id + "/history");
		assertThat(history).hasSize(2).allSatisfy(point -> assertThat(point.get("rowsExamined").asLong()).isEqualTo(1));
		assertThat(history.at("/0/checkedAt").asString()).isLessThan(history.at("/1/checkedAt").asString());
	}

	@Test
	void redundantIndexIsReportedButNotDropped() throws Exception {
		JsonNode items = null;
		for (JsonNode table : get("/api/schema/indexes")) {
			items = table.get("table").asString().equals("order_items") ? table : items;
		}
		assertThat(items.get("indexes")).filteredOn(index -> !index.get("coveredBy").isNull())
			.singleElement()
			.satisfies(index -> {
				assertThat(index.get("name").asString()).isEqualTo("idx_order_items_order");
				assertThat(index.get("coveredBy").asString()).isEqualTo("idx_order_items_order_product");
				assertThat(index.at("/cleanup/hideDdl").asString())
					.isEqualTo("ALTER TABLE `order_items` ALTER INDEX `idx_order_items_order` INVISIBLE");
				assertThat(index.at("/cleanup/dropDdl").asString())
					.isEqualTo("ALTER TABLE `order_items` DROP INDEX `idx_order_items_order`");
			});
	}

	@Test
	void cacheSuggestionIsExplainedButNotVerifiable() throws Exception {
		long id = register("top products",
				"SELECT product_id, SUM(quantity) AS sold FROM order_items GROUP BY product_id ORDER BY sold DESC LIMIT 10",
				List.of());
		post("/api/queries/" + id + "/baseline", 200);
		JsonNode cache = suggestion(id, "CACHE_RESULT");
		assertThat(cache.get("cacheGuide").asString()).contains("EX 60", "order_items");
		post("/api/suggestions/" + cache.get("id").asLong() + "/verify", 409);

		JsonNode index = verify(suggestion(id, "ADD_INDEX"));
		assertThat(index.at("/after/plan/0/key").asString()).isEqualTo("idx_order_items_product_id_quantity");
		assertThat(index.get("status").asString()).isEqualTo("VERIFIED");
	}

	@Test
	void queryThatNoLongerRunsIsFailed() throws Exception {
		MySqlContainers.rootSql("CREATE TABLE sample.temp_orders AS SELECT id FROM sample.orders LIMIT 10");
		long id = register("dropped table", "SELECT id FROM temp_orders", List.of());
		post("/api/queries/" + id + "/baseline", 200);
		MySqlContainers.rootSql("DROP TABLE sample.temp_orders");
		JsonNode check = post("/api/queries/" + id + "/check", 200);
		assertThat(check.get("status").asString()).isEqualTo("FAIL");
		assertThat(check.at("/reasons/0").asString()).contains("실행하지 못했습니다");
	}

	@Test
	void ownTimeLimitIsUsedFromTheNextCheck() throws Exception {
		long id = register("limited", "SELECT id FROM orders WHERE user_id = ?", List.of(7));
		post("/api/queries/" + id + "/baseline", 200);
		String settings = "/api/queries/" + id + "/settings";
		send(MockMvcRequestBuilders.put(settings), Map.of("warnMs", 5, "failMs", 5), 400);
		send(MockMvcRequestBuilders.put(settings), Map.of("failMs", 0), 400);
		send(MockMvcRequestBuilders.put(settings), Map.of("failMs", 0.0001, "owner", " 김 "), 200);
		assertThat(get("/api/queries/" + id).get("owner").asString()).isEqualTo("김");
		JsonNode check = post("/api/queries/" + id + "/check", 200);
		assertThat(check.get("status").asString()).isEqualTo("FAIL");
		assertThat(check.at("/reasons/0").asString()).contains("실패 기준");
		send(MockMvcRequestBuilders.put(settings), Map.of(), 200);
		assertThat(post("/api/queries/" + id + "/check", 200).get("status").asString()).isEqualTo("OK");
	}

	@Test
	void slowLogIsReadAsRawBody() throws Exception {
		byte[] log = """
				# Time: 2026-12-22T01:02:03.000000Z
				# User@Host: app[app] @  [10.0.0.1]  Id:    11
				# Query_time: 1.5  Lock_time: 0.000002 Rows_sent: 1  Rows_examined: 10
				use sample;
				SET timestamp=1766365323;
				SELECT id FROM orders WHERE user_id = 5 AND status = 'PAID';
				""".getBytes(StandardCharsets.UTF_8);
		JsonNode group = json.readTree(call(MockMvcRequestBuilders.post("/api/slow-log")
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.content(log), 200).getContentAsString()).at("/groups/0");
		assertThat(group.get("otherSchema").asBoolean()).isFalse();
		assertThat(group.at("/params/0/value").asInt()).isEqualTo(5);
		assertThat(group.at("/params/1/masked").asBoolean()).isTrue();
	}

	@Test
	void rejectsUnsafeOrInvalidRegistration() throws Exception {
		for (String sql : List.of("DELETE FROM orders", "SELECT 1; DROP TABLE orders", "SELECT id FROM no_such_table",
				"SELECT no_such_column FROM orders", "SELECT user FROM mysql.user", "SELECT id FROM orders WHERE id = ?",
				"")) {
			JsonNode error = send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", "bad", "sql", sql), 400);
			assertThat(error.get("detail").asString()).as(sql).isNotBlank();
		}
		register("dup", "SELECT id FROM orders LIMIT 1", List.of());
		send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", "dup", "sql", "SELECT id FROM orders"), 409);
		post("/api/queries/999999/check", 404);
	}

	@Test
	void checkWithoutBaselineIsConflict() throws Exception {
		long id = register("no baseline", "SELECT id FROM orders LIMIT 1", List.of());
		post("/api/queries/" + id + "/check", 409);
		post("/api/queries/" + id + "/suggestions", 409);
	}

	@Test
	void allSampleQueriesCanBeRegisteredAndPassRightAfterBaseline() throws Exception {
		for (JsonNode query : json.readTree(Files.readString(Path.of("../sample-app/queries.json")))) {
			JsonNode saved = json.readTree(call(MockMvcRequestBuilders.post("/api/queries")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(query)), 201).getContentAsString());
			post("/api/queries/" + saved.get("id").asLong() + "/baseline", 200);
		}
		for (JsonNode check : post("/api/checks/run", 200)) {
			assertThat(check.get("status").asString()).as(check.toString()).isNotEqualTo("FAIL");
		}
	}

	@Test
	void healthReportsAllDatabasesUp() throws Exception {
		assertThat(get("/api/health/dependencies").toString())
			.isEqualTo("{\"tool\":\"UP\",\"target\":\"UP\",\"sandbox\":\"UP\"}");
	}

	private void assertRewriteVerified(String name, String sql, List<Object> params, String rule) throws Exception {
		long id = register(name, sql, params);
		post("/api/queries/" + id + "/baseline", 200);
		JsonNode verification = verify(suggestion(id, rule));
		assertThat(verification.get("status").asString()).as(verification.toString()).isEqualTo("VERIFIED");
		assertThat(verification.get("resultEquivalent").asBoolean()).isTrue();
	}

	private long register(String name, String sql, List<?> params) throws Exception {
		return send(MockMvcRequestBuilders.post("/api/queries"), Map.of("name", name, "sql", sql, "params", params), 201)
			.get("id")
			.asLong();
	}

	private JsonNode suggestion(long queryId, String rule) throws Exception {
		JsonNode all = post("/api/queries/" + queryId + "/suggestions", 200);
		for (JsonNode each : all) {
			if (each.get("ruleCode").asString().equals(rule)) {
				return each;
			}
		}
		throw new AssertionError(rule + " not found in " + all);
	}

	private JsonNode verify(JsonNode suggestion) throws Exception {
		long id = post("/api/suggestions/" + suggestion.get("id").asLong() + "/verify", 202).get("id").asLong();
		return await("/api/verifications/" + id);
	}

	private JsonNode await(String path) throws Exception {
		long deadline = System.currentTimeMillis() + 60_000;
		while (System.currentTimeMillis() < deadline) {
			JsonNode job = get(path);
			if (!List.of("PENDING", "RUNNING").contains(job.get("status").asString())) {
				return job;
			}
			Thread.sleep(200);
		}
		throw new AssertionError(path + " did not finish");
	}

	private String state(long id) throws Exception {
		for (JsonNode query : get("/api/dashboard/summary").get("queries")) {
			if (query.get("id").asLong() == id) {
				return query.get("state").asString();
			}
		}
		throw new AssertionError("query not in summary");
	}

	private JsonNode get(String path) throws Exception {
		return json.readTree(call(MockMvcRequestBuilders.get(path), 200).getContentAsString());
	}

	private JsonNode post(String path, int status) throws Exception {
		return json.readTree(call(MockMvcRequestBuilders.post(path), status).getContentAsString());
	}

	private JsonNode send(MockHttpServletRequestBuilder request, Object body, int status) throws Exception {
		return json.readTree(call(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)),
				status).getContentAsString());
	}

	private MockHttpServletResponse call(MockHttpServletRequestBuilder request, int status) throws Exception {
		MockHttpServletResponse response = mvc.perform(request.with(user(accounts.loadUserByUsername("admin"))).with(csrf())).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
		return response;
	}

}
