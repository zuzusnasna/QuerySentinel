package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.sf.jsqlparser.statement.select.Select;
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
			SELECT * FROM orders WHERE user_id IN (1, 2) AND status = 'PAID' AND created_at >= '2026-01-01' | (`status`, `user_id`, `created_at`)
			SELECT * FROM orders WHERE user_id IN (1, 2) AND status IN ('PAID', 'NEW') AND created_at >= '2026-01-01' | (`user_id`, `status`, `created_at`)
			SELECT status, SUM(user_id) FROM orders GROUP BY status                            | (`status`, `user_id`)
			SELECT * FROM orders WHERE order_no LIKE 'A%'                                      | (`order_no`)
			SELECT * FROM orders WHERE status IS NULL AND user_id = 1                          | (`status`, `user_id`)
			SELECT * FROM orders WHERE user_id = 1 OR user_id = 2                              | (`user_id`)
			SELECT DISTINCT status FROM orders                                                 | (`status`)
			SELECT MAX(user_id) FROM orders WHERE status = 'PAID'                              | (`status`, `user_id`)
			SELECT id FROM orders WHERE id = (SELECT id2 FROM orders WHERE status = 'PAID')    | (`status`)
			SELECT * FROM orders WHERE user_id                                                 | (`user_id`)
			SELECT * FROM orders WHERE (user_id, status) IN ((1, 'A'), (2, 'B'))               | (`user_id`, `status`)
			WITH paid AS (SELECT id FROM orders WHERE status = 'PAID') SELECT id FROM paid     | (`status`)
			""")
	void suggestsCompositeIndex(String sql, String columns) {
		List<Draft> drafts = advise(sql, List.of(fullScan(sql.contains("orders o ") ? "o" : "orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("ADD_INDEX"))
			.singleElement()
			.satisfies(draft -> assertThat(draft.ddl()).endsWith("ON `orders` " + columns));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT * FROM orders WHERE user_id = 1 OR memo = 'x'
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
	void joinsWrittenWithUsingAreUnderstood() {
		var drafts = advise("SELECT i.id FROM orders o JOIN items i USING (order_id)", List.of(fullScan("o"), fullScan("i")), null);
		assertThat(drafts).extracting(Draft::ddl).contains("CREATE INDEX `idx_items_order_id` ON `items` (`order_id`)");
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
			DATE_FORMAT(created_at, '%Y-%m') = '2026-12'             | created_at >= '2026-12-01 00:00:00' AND created_at < '2027-01-01 00:00:00'
			DATE_FORMAT(created_at, '%Y-%m-%d') = '2026-02-28'       | created_at >= '2026-02-28 00:00:00' AND created_at < '2026-03-01 00:00:00'
			DATE(created_at) > '2026-01-01'                          | created_at >= '2026-01-02 00:00:00'
			DATE(created_at) <= '2026-01-01'                         | created_at < '2026-01-02 00:00:00'
			DATE(created_at) BETWEEN '2026-01-01' AND '2026-01-31'   | created_at >= '2026-01-01 00:00:00' AND created_at < '2026-02-01 00:00:00'
			YEAR(created_at) = 2026                                  | created_at >= '2026-01-01 00:00:00' AND created_at < '2027-01-01 00:00:00'
			user_id = 1 AND '2026-12-31' = DATE(created_at)          | user_id = 1 AND created_at >= '2026-12-31 00:00:00' AND created_at < '2027-01-01 00:00:00'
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
			order_no = 123
			order_no IN (123, 456)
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
		assertThat(advisor.advise(new AdvisorInput(sql, schema(), null, heavy, null)).stream()
			.anyMatch(draft -> draft.ruleCode().equals("CACHE_RESULT"))).isEqualTo(expected);
	}

	@Test
	void addsOneIndexPerOrBranch() {
		var drafts = advise("SELECT id FROM orders WHERE (user_id = 1 OR order_no = 'A') AND id > 5",
				List.of(fullScan("orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("OR_INDEXES"))
			.singleElement()
			.extracting(Draft::ddl)
			.isEqualTo("ALTER TABLE `orders` ADD INDEX `idx_orders_user_id` (`user_id`), ADD INDEX `idx_orders_order_no` (`order_no`)");
	}

	@Test
	void splitsOrWhenEveryBranchAlreadyHasIndex() {
		var drafts = advise("SELECT user_id FROM orders WHERE (id = 1 OR id2 = 2) AND status = 'PAID'",
				List.of(fullScan("orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("SPLIT_OR"))
			.singleElement()
			.extracting(Draft::rewrittenSql)
			.isEqualTo("SELECT user_id FROM orders WHERE (id = 1) AND status = 'PAID' UNION ALL "
					+ "SELECT user_id FROM orders WHERE (id2 = 2) AND status = 'PAID' AND (id = 1) IS NOT TRUE");
	}

	@Test
	void joinsAggregatedSubquery() {
		var drafts = advise(
				"SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id = o.id AND i.id > 3) AS cnt FROM orders o WHERE o.user_id = 1",
				List.of(fullScan("o"), dependent("i", 2)), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("JOIN_SUBQUERY"))
			.singleElement()
			.extracting(Draft::rewrittenSql)
			.isEqualTo("SELECT o.id, COALESCE(qs_agg1.qs_value, 0) AS cnt FROM orders o "
					+ "LEFT JOIN (SELECT i.order_id AS qs_key, COUNT(*) AS qs_value FROM items i WHERE i.id > 3 GROUP BY i.order_id) AS qs_agg1 "
					+ "ON qs_agg1.qs_key = o.id WHERE o.user_id = 1");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id = o.id) c FROM orders o LIMIT 5
			SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id > o.id) c FROM orders o
			SELECT o.id, (SELECT i.id FROM items i WHERE i.order_id = o.id LIMIT 1) c FROM orders o
			SELECT o.id, (SELECT COUNT(o.user_id) FROM items i WHERE i.order_id = o.id) c FROM orders o
			""")
	void keepsSubqueryThatCannotBeJoinedSafely(String sql) {
		assertThat(advise(sql, List.of(fullScan("o"), dependent("i", 2)), null))
			.noneMatch(draft -> draft.ruleCode().equals("JOIN_SUBQUERY"));
	}

	@Test
	void keepsSubqueryRepeatedOnlyForFewRows() {
		String sql = "SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id = o.id) c FROM orders o WHERE o.id < 100";
		PlanRow outer = new PlanRow("PRIMARY", "o", "range", "PRIMARY", "PRIMARY", 99L, 100.0, "Using where");
		assertThat(advise(sql, List.of(outer, dependent("i", 10)), null)).noneMatch(draft -> draft.ruleCode().equals("JOIN_SUBQUERY"));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id WHERE o.user_id = 1 OR o.order_no = 'A'
			SELECT o.id FROM items i LEFT JOIN orders o ON i.order_id = o.id WHERE o.user_id = 1 OR o.order_no = 'A'
			SELECT i.id FROM items i WHERE i.order_id IN (SELECT o.id FROM orders o WHERE o.user_id = 1 OR o.order_no = 'A')
			SELECT o.id FROM orders o WHERE o.user_id = 1 OR o.order_no = 'A' UNION ALL SELECT i.id FROM items i WHERE i.id = 1
			""")
	void indexesOrBranchesInJoinsAndSubqueries(String sql) {
		PlanRow keyed = new PlanRow("SIMPLE", "i", "eq_ref", "PRIMARY", "PRIMARY", 1L, 100.0, null);
		assertThat(advise(sql, List.of(fullScan("o"), keyed), null)).filteredOn(draft -> draft.ruleCode().equals("OR_INDEXES"))
			.singleElement()
			.extracting(Draft::ddl)
			.isEqualTo("ALTER TABLE `orders` ADD INDEX `idx_orders_user_id` (`user_id`), ADD INDEX `idx_orders_order_no` (`order_no`)");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id WHERE o.user_id = 1 OR i.id = 2
			SELECT o.id FROM items i LEFT JOIN orders o ON i.order_id = o.id WHERE o.user_id = 1 OR o.order_no IS NULL
			""")
	void indexesNothingWhenOrBranchLeavesTableUnfiltered(String sql) {
		assertThat(advise(sql, List.of(fullScan("o"), fullScan("i")), null)).noneMatch(draft -> draft.ruleCode().equals("OR_INDEXES"));
	}

	@Test
	void indexesJoinColumnSoFilteredTableCanBeReadFirst() {
		PlanRow keyed = new PlanRow("SIMPLE", "o", "eq_ref", "PRIMARY", "PRIMARY", 1L, 10.0, "Using where");
		var drafts = advise("SELECT i.id FROM items i JOIN orders o ON o.id = i.order_id WHERE o.id2 = 5", List.of(fullScan("i"), keyed), null);
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_items_order_id` ON `items` (`order_id`)");
	}

	@Test
	void outerJoinConditionsThatDoNotFilterAreIgnored() {
		assertThat(advise("SELECT i.id FROM items i LEFT JOIN orders o ON o.id = i.order_id AND i.order_id = 3 WHERE o.status IS NULL",
				List.of(fullScan("i"), fullScan("o")), null)).allMatch(draft -> draft.ddl() == null);
	}

	/** 샘플 DB에서 잰 결과: 조건에 맞는 행이 15%를 넘으면 인덱스로 하나씩 찾는 편이 더 느리다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT * FROM orders WHERE status = 'PAID'                               | 100 | true
			SELECT * FROM orders WHERE status = 'PAID'                               | 200 | false
			SELECT id FROM orders WHERE status = 'PAID'                              | 200 | true
			SELECT id FROM orders WHERE status = 'PAID'                              | 900 | false
			SELECT * FROM orders WHERE status = 'PAID' ORDER BY user_id LIMIT 1      | 900 | true
			SELECT * FROM orders WHERE user_id = 1 OR order_no = 'A'                 | 100 | true
			SELECT * FROM orders WHERE user_id = 1 OR order_no = 'A'                 | 200 | false
			""")
	void indexesOnlyWhenFewEnoughRowsMatch(String sql, long matching, boolean expected) {
		var drafts = advisor.advise(new AdvisorInput(sql, schema(), null, measurement(List.of(fullScan("orders")), List.of()), matching));
		assertThat(drafts.stream().anyMatch(draft -> draft.ddl() != null)).isEqualTo(expected);
	}

	@Test
	void readsInSortOrderWhenRangeMatchesTooManyRows() {
		String sql = "SELECT * FROM orders WHERE created_at > '2026-01-01' ORDER BY user_id LIMIT 1";
		var drafts = advisor.advise(new AdvisorInput(sql, schema(), null, measurement(List.of(fullScan("orders")), List.of()), 500L));
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_orders_user_id` ON `orders` (`user_id`)");
	}

	@Test
	void leavesQueriesThatAlreadyReadFewRows() {
		PlanRow scan = new PlanRow("SIMPLE", "orders", "index", null, "idx_id2", 20L, 10.0, "Using where");
		Measurement fast = new Measurement(1L, Kind.CURRENT, new MeasuredValues(0.3, 24, 20, List.of(scan), null, List.of(), 5));
		assertThat(advisor.advise(new AdvisorInput("SELECT * FROM orders WHERE status = 'PAID' ORDER BY id2 LIMIT 20", schema(), null, fast,
				900L))).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE LOWER(order_no) = 'a'          | ((lower(`order_no`)))
			SELECT id FROM orders WHERE TRIM(order_no) IN ('a', 'b')   | ((trim(`order_no`)))
			SELECT id FROM orders WHERE MONTH(created_at) = 3          | ((month(`created_at`)))
			SELECT id FROM orders o WHERE UPPER(o.status) LIKE 'PA%'   | ((upper(`status`)))
			""")
	void indexesFunctionThatRewriteCannotRemove(String sql, String expression) {
		var drafts = advise(sql, List.of(fullScan(sql.contains("orders o ") ? "o" : "orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("FUNCTION_INDEX")).singleElement().satisfies(draft -> {
			assertThat(draft.ddl()).endsWith("ON `orders` " + expression);
			assertThat(draft.rationale()).contains("쓰기 비용이 늘어납니다");
		});
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE YEAR(created_at) = 2026
			SELECT id FROM orders WHERE LOWER(memo) = 'a'
			SELECT id FROM orders WHERE LOWER(order_no) <> 'a'
			SELECT id FROM orders WHERE LOWER(order_no) LIKE '%a'
			SELECT id FROM orders WHERE LOWER(order_no) = LOWER(status)
			SELECT id FROM orders WHERE LOWER(order_no) = 'a' OR user_id = 1
			SELECT id FROM orders WHERE MD5(order_no) = 'a'
			""")
	void leavesFunctionIndexOut(String sql) {
		assertThat(advise(sql, List.of(fullScan("orders")), null)).noneMatch(draft -> draft.ruleCode().equals("FUNCTION_INDEX"));
	}

	@Test
	void unwrapsConditionInsideCte() {
		assertThat(advise("WITH d AS (SELECT id FROM orders WHERE YEAR(created_at) = 2026) SELECT id FROM d", List.of(fullScan("orders")), null))
			.first()
			.extracting(Draft::rewrittenSql)
			.isEqualTo("WITH d AS (SELECT id FROM orders WHERE created_at >= '2026-01-01 00:00:00' AND created_at < '2027-01-01 00:00:00') SELECT id FROM d");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE user_id = 1                                 | 7
			SELECT id FROM orders WHERE user_id = 1 ORDER BY created_at LIMIT 1     | 1
			SELECT id FROM orders WHERE user_id > 1 ORDER BY created_at LIMIT 1     | 7
			""")
	void predictsRowsAfterFix(String sql, long rows) {
		assertThat(advise(sql, List.of(fullScan("orders")), null)).singleElement().satisfies(draft -> {
			assertThat(draft.predictedRows()).isEqualTo(rows);
			assertThat(draft.expectedImprovement()).contains("1,000행", "약 " + rows + "행");
		});
	}

	@Test
	void countsRowsOnlyWhenOneTableIsRead() {
		assertThat(RowPrediction.countSql(select("SELECT id FROM orders WHERE user_id = 1")))
			.isEqualTo("SELECT COUNT(*) FROM orders WHERE user_id = 1");
		assertThat(RowPrediction.countSql(select("SELECT p.id, (SELECT COUNT(*) FROM items i WHERE i.id = p.id) c FROM products p WHERE p.id < 9")))
			.isNull();
		assertThat(RowPrediction.countSql(select("SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id WHERE o.id = 1"))).isNull();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT i.id FROM items i WHERE i.order_id IN (SELECT o.id FROM orders o WHERE o.status = 'PAID')       | (`order_id`)
			SELECT o.id FROM orders o WHERE NOT EXISTS (SELECT 1 FROM items i WHERE i.order_id = o.id + 500000)    | (`order_id`)
			WITH RECURSIVE t AS (SELECT id FROM items WHERE id = 1 UNION ALL SELECT i.id FROM items i JOIN t ON i.order_id = t.id) SELECT id FROM t | (`order_id`)
			""")
	void indexesColumnLookedUpFromComputedValues(String sql, String columns) {
		assertThat(advise(sql, List.of(fullScan("i")), null)).extracting(Draft::ddl).anySatisfy(ddl -> assertThat(ddl).endsWith("ON `items` " + columns));
	}

	/** 범위에 맞는 행이 많아 하나씩 찾기는 느려도, 인덱스만 읽으면 빠르다. */
	@Test
	void coversQueryWhenRangeIsTooWideForLookups() {
		var drafts = advisor.advise(new AdvisorInput("SELECT status, COUNT(*) FROM orders WHERE created_at >= '2026-01-01' GROUP BY status", schema(), null,
				measurement(List.of(fullScan("orders")), List.of()), 500L));
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_orders_created_at_status` ON `orders` (`created_at`, `status`)");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE status <=> 'PAID'                                                                                              | orders | (`status`)
			SELECT id FROM orders WHERE status IS NOT NULL                                                                                             | orders | (`status`)
			SELECT id FROM orders WHERE status IS NOT NULL ORDER BY status DESC LIMIT 30                                                               | orders | (`status`)
			SELECT id FROM orders WHERE status NOT IN ('A', 'B')                                                                                       | orders | (`status`)
			SELECT o.id FROM orders o JOIN orders j ON j.user_id = o.id AND j.created_at BETWEEN o.created_at AND o.created_at WHERE o.status = 'PAID' | j      | (`user_id`, `created_at`)
			""")
	void indexesMoreKindsOfConditions(String sql, String alias, String columns) {
		assertThat(advise(sql, List.of(fullScan(alias)), null)).extracting(Draft::ddl).anySatisfy(ddl -> assertThat(ddl).endsWith(columns));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT MIN(created_at), MAX(created_at) FROM orders WHERE id2 = 5                        | (`id2`, `created_at`)
			SELECT status, SUM(user_id) FROM orders WHERE id2 >= 5 AND id2 < 900 GROUP BY status     | (`id2`, `status`, `user_id`)
			""")
	void widensIndexSoThatAggregateReadsIndexOnly(String sql, String columns) {
		PlanRow indexed = new PlanRow("SIMPLE", "orders", "range", "idx_id2", "idx_id2", 900L, 100.0, "Using index condition");
		assertThat(advise(sql, List.of(indexed), null)).extracting(Draft::ddl).anySatisfy(ddl -> assertThat(ddl).endsWith(columns));
	}

	@Test
	void indexesCorrelatedMaximum() {
		PlanRow looked = new PlanRow("DEPENDENT SUBQUERY", "i", "ref", "k", "k", 900L, 100.0, null);
		assertThat(advise("SELECT o.id, (SELECT MAX(i.id) FROM items i WHERE i.order_id = o.id) FROM orders o WHERE o.id2 = 1", List.of(looked), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).endsWith("ON `items` (`order_id`, `id`)"));
	}

	@Test
	void treatsPrimaryKeyAsTrailingColumnOfSecondaryIndex() {
		assertThat(advise("SELECT id, memo FROM orders ORDER BY id2 DESC, id DESC LIMIT 10 OFFSET 100000", List.of(fullScan("orders")), null))
			.filteredOn(draft -> draft.rewrittenSql() != null)
			.isNotEmpty()
			.allSatisfy(draft -> assertThat(draft.ddl()).isNull());
	}

	@Test
	void coversDrivingRangeWithRangeColumnFirst() {
		PlanRow driving = new PlanRow("SIMPLE", "r", "range", "idx_created", "idx_created", 900L, 100.0, "Using where; Using filesort");
		PlanRow looked = new PlanRow("SIMPLE", "o", "eq_ref", "PRIMARY", "PRIMARY", 1L, 100.0, null);
		assertThat(advise("SELECT o.id, r.id FROM orders r JOIN orders o ON o.id = r.user_id WHERE r.created_at >= '2026-12-01' ORDER BY r.id",
				List.of(driving, looked), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).contains("ON `orders` (`created_at`, `user_id`"));
	}

	@Test
	void indexesColumnOfMinAndMaxPair() {
		assertThat(advise("SELECT MAX(created_at), MIN(created_at) FROM orders WHERE status = 'PAID'", List.of(fullScan("orders")), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).endsWith("ON `orders` (`status`, `created_at`)"));
	}

	@Test
	void indexesColumnSearchedByNotIn() {
		PlanRow outer = new PlanRow("PRIMARY", "orders", "ref", "idx_id2", "idx_id2", 900L, 100.0, "Using where");
		PlanRow inner = new PlanRow("SUBQUERY", "orders", "ALL", null, null, 1000L, 90.0, "Using where");
		assertThat(advise("SELECT COUNT(*) FROM orders WHERE id2 = 1 AND id NOT IN (SELECT user_id FROM orders WHERE user_id IS NOT NULL)",
				List.of(outer, inner), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).endsWith("ON `orders` (`user_id`)"));
	}

	@Test
	void coversColumnPickedByLatestRowSubquery() {
		PlanRow looked = new PlanRow("DEPENDENT SUBQUERY", "f", "ref", "idx_id2", "idx_id2", 900L, 100.0, "Using filesort");
		assertThat(advise("SELECT o.id, (SELECT f.status FROM orders f WHERE f.user_id = o.id ORDER BY f.created_at DESC, f.id DESC LIMIT 1) FROM orders o WHERE o.id < 300",
				List.of(looked), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).contains("(`user_id`, `created_at`, `id`, `status`)"));
	}

	@Test
	void coversSeveralSubqueriesWithOneIndex() {
		PlanRow looked = new PlanRow("DEPENDENT SUBQUERY", "f", "ref", "idx_id2", "idx_id2", 900L, 100.0, null);
		assertThat(advise("SELECT o.id, (SELECT COUNT(*) FROM orders f WHERE f.user_id = o.id), (SELECT SUM(f.id2) FROM orders f WHERE f.user_id = o.id AND f.status = 'PAID') FROM orders o WHERE o.id IN (1, 2)",
				List.of(looked), null))
			.extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).contains("(`user_id`, `status`, `id2`)"));
	}

	@Test
	void indexesWhenCurrentIndexReadsFarMoreThanMatches() {
		PlanRow partial = new PlanRow("SIMPLE", "orders", "range", "idx_id2", "idx_id2", 900L, 100.0, "Using index condition");
		var drafts = advisor.advise(new AdvisorInput("SELECT * FROM orders WHERE user_id = 1 AND id2 > 5", schema(), null, measurement(List.of(partial), List.of()), 7L));
		assertThat(drafts).extracting(Draft::ddl).containsExactly("CREATE INDEX `idx_orders_user_id_id2` ON `orders` (`user_id`, `id2`)");
	}

	@Test
	void turnsCountOfAnotherTablesKeyIntoExists() {
		assertThat(advise("SELECT o.id FROM orders o WHERE (SELECT COUNT(i.id) FROM items i WHERE i.order_id = o.id) >= 1", List.of(), null))
			.extracting(Draft::rewrittenSql)
			.anySatisfy(sql -> assertThat(sql).contains("EXISTS (SELECT 1 FROM items i"));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT x.id FROM (SELECT e.id, e.order_id, ROW_NUMBER() OVER (PARTITION BY e.order_id ORDER BY e.id DESC) AS rn FROM items e) x WHERE x.order_id = 5
			WITH x AS (SELECT e.id, e.order_id AS owner, RANK() OVER (PARTITION BY e.order_id ORDER BY e.id) AS rn FROM items e) SELECT x.id FROM x WHERE x.owner = 5 AND x.rn = 1
			SELECT x.id FROM (SELECT id, order_id FROM items) x WHERE x.order_id = 5
			""")
	void indexesColumnFilteredOutsideDerivedTable(String sql) {
		assertThat(advise(sql, List.of(fullScan("e"), fullScan("items")), null)).extracting(Draft::ddl)
			.anySatisfy(ddl -> assertThat(ddl).endsWith("ON `items` (`order_id`)"));
	}

	@Test
	void doesNotPushFilterThroughWindowOverOtherRows() {
		String sql = "SELECT x.id FROM (SELECT e.id, e.order_id, ROW_NUMBER() OVER (ORDER BY e.id) AS rn FROM items e) x WHERE x.order_id = 5";
		assertThat(advise(sql, List.of(fullScan("e")), null)).extracting(Draft::ddl).noneSatisfy(ddl -> assertThat(ddl).contains("order_id"));
	}

	@Test
	void offersEachRangeColumn() {
		assertThat(advise("SELECT id FROM orders WHERE created_at >= '2026-01-01' AND user_id > 5", List.of(fullScan("orders")), null))
			.extracting(Draft::ddl)
			.containsExactly("CREATE INDEX `idx_orders_created_at` ON `orders` (`created_at`)",
					"CREATE INDEX `idx_orders_user_id` ON `orders` (`user_id`)");
	}

	@Test
	void keepsNullOrderAndPatternOperatorOnPostgres() {
		TableInfo orders = schema().get("orders");
		Map<String, TableInfo> postgres = Map.of("orders", new TableInfo("orders", 1000, orders.columns(),
				List.of(new IndexInfo("orders", "idx_no", false, List.of("order_no"))), Map.of(), false));
		var sorted = advisor.advise(new AdvisorInput("SELECT id FROM orders ORDER BY created_at DESC NULLS LAST LIMIT 10", postgres, null,
				measurement(List.of(fullScan("orders")), List.of()), 7L));
		assertThat(sorted).extracting(Draft::ddl).anySatisfy(ddl -> assertThat(ddl).endsWith("(`created_at` DESC NULLS LAST)"));
		var liked = advisor.advise(new AdvisorInput("SELECT id FROM orders WHERE order_no LIKE 'A-1%'", postgres, null,
				measurement(List.of(fullScan("orders")), List.of()), 7L));
		assertThat(liked).extracting(Draft::ddl).anySatisfy(ddl -> assertThat(ddl).endsWith("(`order_no` text_pattern_ops)"));
	}

	@Test
	void addsIndexedVariantOfRewriteWhenOnlyPartOfConditionIsIndexed() {
		var drafts = advise("SELECT id FROM orders WHERE id2 = 1 AND YEAR(created_at) = 2026", List.of(fullScan("orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("UNWRAP_CONDITION")).extracting(Draft::ddl)
			.containsExactly(null, "CREATE INDEX `idx_orders_id2_created_at` ON `orders` (`id2`, `created_at`)");
	}

	@Test
	void indexesFilterOfDeepOffsetPage() {
		var drafts = advise("SELECT id, memo FROM orders WHERE user_id = 1 ORDER BY id LIMIT 10 OFFSET 100000", List.of(fullScan("orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("DEFER_OFFSET")).extracting(Draft::ddl)
			.containsExactly("CREATE INDEX `idx_orders_user_id_id` ON `orders` (`user_id`, `id`)");
	}

	@Test
	void splitsSortedOrAcrossJoinAndAddsMissingIndexes() {
		var drafts = advise("SELECT o.id, o.order_no FROM orders o JOIN items i ON i.id = o.user_id WHERE i.id = 5 OR o.order_no = 'A' ORDER BY o.id",
				List.of(fullScan("o"), fullScan("i")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("SPLIT_OR")).singleElement().satisfies(draft -> {
			assertThat(draft.rewrittenSql()).contains(" UNION ").endsWith("ORDER BY id");
			assertThat(draft.ddl()).isEqualTo("ALTER TABLE `orders` ADD INDEX `idx_orders_user_id` (`user_id`), ADD INDEX `idx_orders_order_no` (`order_no`)");
		});
	}

	@Test
	void offersPostgresIndexWithIsNullColumnAfterSortColumns() {
		String sql = "SELECT * FROM orders WHERE user_id = 1 AND status IS NULL ORDER BY created_at LIMIT 20";
		var drafts = advisor.advise(new AdvisorInput(sql, postgres(schema()), null, measurement(List.of(fullScan("orders")), List.of()), 7L));
		assertThat(drafts).extracting(Draft::ddl).anyMatch(ddl -> ddl.endsWith("(`user_id`, `created_at`, `status`)"));
	}

	@Test
	void offersBothColumnOrdersForAJoinTableWithoutFilter() {
		var drafts = advise("SELECT o.id FROM items i JOIN orders o ON o.id = i.order_id JOIN orders u ON u.id = i.id WHERE u.status = 'PAID'",
				List.of(fullScan("o"), fullScan("i"), fullScan("u")), null);
		assertThat(drafts).extracting(Draft::ddl).anyMatch(ddl -> ddl.endsWith("ON `items` (`order_id`, `id`)"))
			.anyMatch(ddl -> ddl.endsWith("ON `items` (`id`, `order_id`)"));
	}

	@Test
	void indexesBothColumnsOfAComparedFallbackPair() {
		var drafts = advise("SELECT COUNT(*) FROM orders WHERE COALESCE(user_id, id) > 100", List.of(fullScan("orders")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("UNWRAP_CONDITION")).singleElement().satisfies(draft -> {
			assertThat(draft.rewrittenSql()).contains(" OR ");
			assertThat(draft.ddl()).endsWith("ON `orders` (`user_id`, `id`)");
		});
	}

	@Test
	void indexesInSubqueryColumnBeforeRange() {
		var drafts = advise("SELECT o.id FROM orders o WHERE o.user_id IN (SELECT i.id FROM items i WHERE i.order_id = 5) AND o.created_at >= '2026-01-01'",
				List.of(fullScan("o"), fullScan("i")), null);
		assertThat(drafts).extracting(Draft::ddl).anyMatch(ddl -> ddl != null && ddl.endsWith("ON `orders` (`user_id`, `created_at`)"));
	}

	@Test
	void turnsJoinedAggregateOfFewRowsIntoSubqueryAndIndexesTheFilter() {
		var drafts = advise("SELECT o.id, COALESCE(x.c, 0) FROM orders o LEFT JOIN (SELECT order_id, COUNT(*) AS c FROM items GROUP BY order_id) x ON x.order_id = o.id "
				+ "WHERE o.user_id = 7 ORDER BY o.id", List.of(fullScan("o"), fullScan("items")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("CORRELATE_AGGREGATE") && draft.ddl() != null).singleElement().satisfies(draft -> {
			assertThat(draft.rewrittenSql()).contains("(SELECT COUNT(*) FROM items WHERE items.order_id = o.id)").doesNotContain("GROUP BY");
			assertThat(draft.ddl()).endsWith("ON `orders` (`user_id`, `id`)");
		});
	}

	@Test
	void offersIndexesOfBothJoinedTablesAsOneFix() {
		var drafts = advise("SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id WHERE o.status = 'PAID'", List.of(fullScan("o"), fullScan("i")), null);
		assertThat(drafts).filteredOn(draft -> draft.ruleCode().equals("ADD_INDEXES")).singleElement().extracting(Draft::ddl)
			.isEqualTo("CREATE INDEX `idx_orders_status` ON `orders` (`status`);\nCREATE INDEX `idx_items_order_id` ON `items` (`order_id`)");
	}

	private static Select select(String sql) {
		return SelectParser.parse(sql).select();
	}

	private static PlanRow dependent(String alias, long rows) {
		return new PlanRow("DEPENDENT SUBQUERY", alias, "ref", "k", "k", rows, 100.0, null);
	}

	@Test
	void doesNotDeferShallowOffset() {
		assertThat(advise("SELECT id FROM orders ORDER BY id LIMIT 10 OFFSET 20", List.of(), null)).isEmpty();
	}

	private List<Draft> advise(String sql, List<PlanRow> plan, Measurement baseline) {
		List<Draft> drafts = advisor.advise(new AdvisorInput(sql, schema(), baseline, measurement(plan, List.of()), 7L));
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
		orders.put("id2", "bigint");
		orders.put("order_no", "varchar");
		orders.put("user_id", "bigint");
		orders.put("status", "varchar");
		orders.put("memo", "text");
		orders.put("created_at", "datetime");
		return Map.of("orders", table("orders", orders), "items",
				table("items", new LinkedHashMap<>(Map.of("id", "bigint", "order_id", "bigint"))));
	}

	private static Map<String, TableInfo> postgres(Map<String, TableInfo> mysql) {
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		mysql.forEach((name, table) -> tables.put(name,
				new TableInfo(name, table.estimatedRows(), table.columns(), table.indexes(), Map.of(), false)));
		return tables;
	}

	private static TableInfo table(String name, Map<String, String> columns) {
		List<IndexInfo> indexes = new ArrayList<>(List.of(new IndexInfo(name, "PRIMARY", true, List.of("id"))));
		if (columns.containsKey("id2")) {
			indexes.add(new IndexInfo(name, "idx_id2", false, List.of("id2")));
		}
		return new TableInfo(name, 1000, columns, indexes);
	}

}
