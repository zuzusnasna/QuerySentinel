package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RuleAdvisorTests {

	private final RuleAdvisor advisor = new RuleAdvisor();

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT * FROM orders WHERE user_id = 1                                             | (`user_id`)
			SELECT * FROM orders WHERE created_at > '2026-01-01' AND status = 'PAID'           | (`status`, `created_at`)
			SELECT * FROM orders WHERE status = 'PAID' ORDER BY created_at DESC LIMIT 5        | (`status`, `created_at`)
			SELECT * FROM orders WHERE status = 'PAID' ORDER BY created_at DESC, id            | (`status`, `created_at` DESC, `id`)
			SELECT * FROM orders o WHERE (o.status = 'PAID') AND o.user_id IN (1, 2)           | (`status`, `user_id`)
			SELECT status, SUM(user_id) FROM orders GROUP BY status                            | (`status`, `user_id`)
			SELECT * FROM orders WHERE order_no LIKE 'A%'                                      | (`order_no`)
			""")
	void suggestsCompositeIndex(String sql, String columns) {
		List<Draft> drafts = advise(sql, List.of(fullScan(sql.contains("orders o ") ? "o" : "orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("ADD_INDEX"))
			.singleElement()
			.satisfies(draft -> assertThat(draft.ddl()).endsWith("ON `orders` " + columns));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT * FROM orders WHERE user_id = 1 OR status = 'PAID'
			SELECT * FROM orders WHERE order_no LIKE '%A'
			SELECT * FROM orders WHERE memo = 'x'
			SELECT * FROM orders WHERE id = 1
			SELECT * FROM orders
			""")
	void suggestsNoIndexWhenItWouldNotHelp(String sql) {
		assertThat(advise(sql, List.of(fullScan("orders")), null)).noneMatch(draft -> draft.ddl() != null);
	}

	@Test
	void indexesJoinColumnOfInnerTableOnly() {
		var drafts = advise("SELECT i.id FROM orders o JOIN items i ON i.order_id = o.id",
				List.of(fullScan("o"), fullScan("i")), null);
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_items_order_id` ON `items` (`order_id`)");
	}

	@Test
	void indexesCorrelatedSubqueryColumn() {
		PlanRow inner = new PlanRow("DEPENDENT SUBQUERY", "i", "ALL", null, null, 1000L, 10.0, "Using where");
		var drafts = advise("SELECT o.id FROM orders o WHERE EXISTS (SELECT 1 FROM items i WHERE i.order_id = o.id)",
				List.of(fullScan("o"), inner), null);
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_items_order_id` ON `items` (`order_id`)");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			DATE(created_at) = '2026-12-31'                          | created_at >= '2026-12-31 00:00:00' AND created_at < '2027-01-01 00:00:00'
			DATE(created_at) > '2026-01-01'                          | created_at >= '2026-01-02 00:00:00'
			DATE(created_at) <= '2026-01-01'                         | created_at < '2026-01-02 00:00:00'
			DATE(created_at) BETWEEN '2026-01-01' AND '2026-01-31'   | created_at >= '2026-01-01 00:00:00' AND created_at < '2026-02-01 00:00:00'
			YEAR(created_at) = 2026                                  | created_at >= '2026-01-01 00:00:00' AND created_at < '2027-01-01 00:00:00'
			order_no = 123                                           | order_no = '123'
			user_id + 1 = 100                                        | user_id = 99
			""")
	void unwrapsConditionAndAddsIndex(String before, String after) {
		var drafts = advise("SELECT id FROM orders WHERE " + before, List.of(fullScan("orders")), null);
		assertThat(drafts).first().satisfies(draft -> {
			assertThat(draft.rewrittenSql()).isEqualTo("SELECT id FROM orders WHERE " + after);
			assertThat(draft.ddl()).startsWith("CREATE INDEX");
		});
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			DATE(created_at) = 'not a date'
			DATE(order_no) = '2026-01-01'
			user_id = 1
			order_no = '123'
			""")
	void leavesOtherConditionsAlone(String condition) {
		assertThat(advise("SELECT id FROM orders WHERE " + condition, List.of(fullScan("orders")), null))
			.allMatch(draft -> draft.rewrittenSql() == null);
	}

	@Test
	void restoresIndexUsedByBaselineOnce() {
		IndexInfo lost = new IndexInfo("orders", "idx_user", false, List.of("user_id"));
		Measurement baseline = measurement(
				List.of(new PlanRow("SIMPLE", "orders", "ref", "idx_user", "idx_user", 10L, 100.0, null)), List.of(lost));
		var drafts = advise("SELECT id FROM orders WHERE user_id = 1", List.of(fullScan("orders")), baseline);
		assertThat(drafts).singleElement().satisfies(draft -> {
			assertThat(draft.ruleCode()).isEqualTo("RESTORE_INDEX");
			assertThat(draft.ddl()).isEqualTo("CREATE INDEX `idx_user` ON `orders` (`user_id`)");
		});
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE user_id = 1                   | false
			SELECT id FROM orders WHERE DATE(created_at) = '2026-01-01' | false
			SELECT status, SUM(user_id) FROM orders GROUP BY status   | true
			SELECT id FROM orders WHERE order_no LIKE '%A'            | true
			""")
	void suggestsCacheOnlyWhenReadsCannotBeReduced(String sql, boolean expected) {
		Measurement heavy = new Measurement(1L, Kind.CURRENT,
				new MeasuredValues(300, 200_000, 5, List.of(fullScan("orders")), null, List.of(), 5));
		assertThat(advisor.advise(new AdvisorInput(sql, schema(), null, heavy)).stream()
			.anyMatch(draft -> draft.ruleCode().equals("CACHE_RESULT"))).isEqualTo(expected);
	}

	@Test
	void doesNotDeferShallowOffset() {
		assertThat(advise("SELECT id FROM orders ORDER BY id LIMIT 10 OFFSET 20", List.of(), null)).isEmpty();
	}

	private List<Draft> advise(String sql, List<PlanRow> plan, Measurement baseline) {
		List<Draft> drafts = advisor.advise(new AdvisorInput(sql, schema(), baseline, measurement(plan, List.of())));
		SuggestionGuard guard = new SuggestionGuard();
		assertThat(drafts).allSatisfy(draft -> assertThat(guard.check(sql, draft.ddl(), draft.rewrittenSql())).isNull());
		return drafts;
	}

	private static PlanRow fullScan(String alias) {
		return new PlanRow("SIMPLE", alias, "ALL", null, null, 1000L, 10.0, "Using where");
	}

	private static Measurement measurement(List<PlanRow> plan, List<IndexInfo> indexes) {
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(10, 1000, 1, plan, null, indexes, 5));
	}

	private static Map<String, TableInfo> schema() {
		Map<String, String> orders = new LinkedHashMap<>();
		orders.put("id", "bigint");
		orders.put("order_no", "varchar");
		orders.put("user_id", "bigint");
		orders.put("status", "varchar");
		orders.put("memo", "text");
		orders.put("created_at", "datetime");
		return Map.of("orders", table("orders", orders), "items",
				table("items", new LinkedHashMap<>(Map.of("id", "bigint", "order_id", "bigint"))));
	}

	private static TableInfo table(String name, Map<String, String> columns) {
		return new TableInfo(name, 1000, columns,
				List.of(new IndexInfo(name, "PRIMARY", true, new ArrayList<>(List.of("id")))));
	}

}
