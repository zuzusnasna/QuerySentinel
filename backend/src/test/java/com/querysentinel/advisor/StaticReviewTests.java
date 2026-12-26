package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class StaticReviewTests {

	private static final Map<String, TableInfo> SCHEMA = schema(1_000_000);

	private static Map<String, TableInfo> schema(long rows) {
		return Map.of("orders", new TableInfo("orders", rows,
				Map.of("id", "bigint", "user_id", "bigint", "status", "varchar", "created_at", "datetime", "phone", "varchar", "memo", "text"),
				List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")),
						new IndexInfo("orders", "idx_user", false, List.of("user_id")))),
				"items",
				new TableInfo("items", rows, Map.of("id", "bigint", "order_id", "bigint", "name", "varchar"),
						List.of(new IndexInfo("items", "PRIMARY", true, List.of("id")))));
	}

	private static List<String> codes(String sql) {
		return StaticReview.review(sql, SCHEMA).stream().map(StaticIssue::code).toList();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "SELECT id FROM orders WHERE status = ?|MISSING_INDEX",
			"SELECT id FROM orders WHERE user_id = ? ORDER BY created_at DESC LIMIT 20|SORT_WITHOUT_INDEX",
			"SELECT id FROM orders WHERE user_id = ? AND status = ?|PARTIAL_INDEX",
			"SELECT i.name FROM orders o JOIN items i ON i.order_id = o.id WHERE o.id = ?|JOIN_WITHOUT_INDEX",
			"SELECT id FROM orders|UNBOUNDED_READ", "SELECT id FROM orders ORDER BY RAND() LIMIT 1|ORDER_BY_RAND",
			"SELECT id FROM orders ORDER BY id LIMIT 20 OFFSET 100000|DEEP_OFFSET",
			"SELECT id FROM orders ORDER BY id LIMIT ? OFFSET ?|VARIABLE_OFFSET",
			"SELECT * FROM orders WHERE id = ?|SELECT_LARGE_COLUMNS",
			"SELECT id FROM orders WHERE user_id = ? OR status = ?|OR_WITHOUT_INDEX",
			"SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id WHERE o.user_id = ? OR o.status = ?|OR_WITHOUT_INDEX",
			"SELECT id FROM items WHERE order_id IN (SELECT id FROM orders WHERE user_id = ? OR status = ?)|OR_WITHOUT_INDEX",
			"SELECT o.id FROM orders o JOIN items i ON i.id = o.user_id WHERE o.status = ?|MISSING_INDEX",
			"SELECT o.id FROM orders o WHERE NOT EXISTS (SELECT 1 FROM items i WHERE i.order_id = o.id) AND o.id < ?|JOIN_WITHOUT_INDEX",
			"SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id = o.id) FROM orders o WHERE o.id = ?|REPEATED_SUBQUERY" })
	void eachProblemIsNamed(String sql, String code) {
		assertThat(codes(sql)).contains(code);
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT id FROM orders WHERE id = ?", "SELECT id FROM orders WHERE user_id = ? LIMIT 20",
			"SELECT id FROM orders WHERE user_id = ? ORDER BY id DESC LIMIT 20", "SELECT COUNT(*) FROM orders",
			"SELECT status FROM orders WHERE user_id IN (?)", "SELECT id FROM orders ORDER BY id DESC LIMIT 20",
			"SELECT id FROM orders WHERE id = ? AND status = ?", "SELECT DISTINCT status FROM orders",
			"SELECT id FROM orders WHERE user_id = ? AND (status = ? OR created_at > ?)",
			"SELECT o.id FROM orders o JOIN items i ON i.id = o.user_id WHERE i.id = ? AND (o.status = ? OR o.created_at > ?)",
			"SELECT o.id FROM orders o JOIN items i ON i.id = o.user_id WHERE o.status = ? OR i.id = ?",
			"SELECT t.id FROM (SELECT id FROM orders WHERE user_id = ?) t" })
	void goodQueriesAreLeftAlone(String sql) {
		assertThat(codes(sql)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT * FROM logs WHERE session_id = ? ORDER BY audit_id DESC LIMIT ? OFFSET ?",
			"SELECT id FROM logs WHERE session_id = ? ORDER BY audit_id LIMIT 20",
			"SELECT id FROM logs WHERE session_id = ? AND audit_id > ?",
			"SELECT id FROM logs WHERE actor_id = ? ORDER BY audit_id LIMIT 20" })
	void descendingIndexesAlreadyServeTheQuery(String sql) {
		Map<String, TableInfo> schema = Map.of("logs",
				new TableInfo("logs", 1_000_000, Map.of("id", "bigint", "session_id", "bigint", "actor_id", "bigint", "audit_id", "bigint"),
						List.of(new IndexInfo("logs", "logs_session", false, List.of("session_id", "audit_id DESC")),
								new IndexInfo("logs", "logs_actor", false, List.of("actor_id DESC", "audit_id DESC")))));

		assertThat(StaticReview.review(sql, schema)).extracting(StaticIssue::code)
			.doesNotContain("SORT_WITHOUT_INDEX", "MISSING_INDEX", "PARTIAL_INDEX");
	}

	/** LIMIT이 없으면 맞는 행을 모두 읽으므로, 정렬 순서의 인덱스는 읽는 양을 줄이지 못한다. */
	@Test
	void sortingEveryMatchingRowIsNotAMissingIndex() {
		assertThat(codes("SELECT id FROM orders WHERE user_id = ? ORDER BY created_at")).isEmpty();
	}

	@Test
	void wrappedColumnsComeWithTheRewrittenQuery() {
		assertThat(StaticReview.review("SELECT id FROM orders WHERE DATE(created_at) = '2026-01-31'", SCHEMA))
			.filteredOn(issue -> issue.code().equals("FUNCTION_ON_COLUMN"))
			.singleElement()
			.satisfies(issue -> assertThat(issue.rewrittenSql()).contains("created_at >= '2026-01-31", "created_at < '2026-02-01"));
		// 값을 모르면 고친 쿼리는 줄 수 없지만 문제는 알린다
		assertThat(StaticReview.review("SELECT id FROM orders WHERE DATE(created_at) = ?", SCHEMA))
			.filteredOn(issue -> issue.code().equals("FUNCTION_ON_COLUMN"))
			.singleElement()
			.satisfies(issue -> assertThat(issue.rewrittenSql()).isNull());
	}

	@Test
	void quotedNamesDoNotBreakTheCodeInTheReason() {
		assertThat(StaticReview.review("SELECT `id` FROM `orders` WHERE DATE(`created_at`) = ?", SCHEMA)).extracting(StaticIssue::reason)
			.anySatisfy(reason -> assertThat(reason).startsWith("`DATE(created_at) = ?`"));
	}

	@Test
	void computedStatesAreNotWrappedColumns() {
		assertThat(codes("SELECT id FROM orders WHERE user_id = ? AND ? = (CASE WHEN status = 'PAID' THEN 1 ELSE 0 END)"))
			.doesNotContain("FUNCTION_ON_COLUMN");
	}

	@Test
	void conditionsAppliedAfterAnotherIndexAreNotUrgent() {
		assertThat(StaticReview.review("SELECT id FROM orders WHERE user_id = ? AND phone LIKE '%1'", SCHEMA)).singleElement()
			.extracting(StaticIssue::severity)
			.isEqualTo(Severity.LOW);
		assertThat(StaticReview.review("SELECT id FROM orders WHERE phone = 1", SCHEMA)).first()
			.extracting(StaticIssue::code, StaticIssue::severity)
			.containsExactly("IMPLICIT_CONVERSION", Severity.HIGH);
	}

	@Test
	void indexForRepeatedSubqueryStartsFromTheOuterRow() {
		assertThat(StaticReview.review("SELECT o.id, (SELECT COUNT(*) FROM items i WHERE i.order_id = o.id AND i.name > ?) FROM orders o WHERE o.id = ?", SCHEMA))
			.filteredOn(issue -> issue.code().equals("MISSING_INDEX"))
			.singleElement()
			.extracting(StaticIssue::indexColumns)
			.isEqualTo(List.of("order_id", "name"));
	}

	@Test
	void smallTablesAreNotUrgent() {
		String sql = "SELECT id FROM orders WHERE status = ?";
		assertThat(StaticReview.review(sql, SCHEMA).getFirst().severity()).isEqualTo(Severity.HIGH);
		assertThat(StaticReview.review(sql, schema(5_000)).getFirst().severity()).isEqualTo(Severity.MEDIUM);
		assertThat(StaticReview.review(sql, schema(10)).getFirst().severity()).isEqualTo(Severity.LOW);
		assertThat(StaticReview.review(sql, schema(StaticReview.UNKNOWN_ROWS)).getFirst().severity()).isEqualTo(Severity.HIGH);
	}

	/** 벤치마크에 없는 스키마로, 효과 없는 인덱스를 빼는 규칙이 필요한 것까지 빼지 않는지 본다. */
	private static Map<String, TableInfo> shop(long customers, long orders) {
		return Map.of("customers",
				new TableInfo("customers", customers, Map.of("id", "bigint", "grade", "varchar"),
						List.of(new IndexInfo("customers", "PRIMARY", true, List.of("id")))),
				"orders",
				new TableInfo("orders", orders,
						Map.of("id", "bigint", "customer_id", "bigint", "state", "varchar", "paid_at", "datetime", "deleted_at", "datetime",
								"coupon", "varchar"),
						List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")),
								new IndexInfo("orders", "idx_customer", false, List.of("customer_id")),
								new IndexInfo("orders", "idx_state", false, List.of("state")))));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			// 고객 한 명의 주문이 몇 건인지 모르거나 적으면 컬럼을 덧붙이지 않는다
			"-1|-1|SELECT id FROM orders WHERE customer_id = ? AND coupon = ?|false",
			"1000000|3000000|SELECT id FROM orders WHERE customer_id = ? AND coupon = ?|false",
			// 고객 한 명에 주문이 많으면 덧붙인다
			"100|5000000|SELECT id FROM orders WHERE customer_id = ? AND coupon = ?|true",
			// 값 종류가 적은 컬럼의 인덱스는 뒤 컬럼이 거른다
			"-1|-1|SELECT id FROM orders WHERE state = ? AND paid_at > ?|true",
			// 기본 키로 찾아 들어오는 조인은 한 행이다
			"-1|-1|SELECT o.id FROM customers c JOIN orders o ON o.id = c.id WHERE c.grade = ? AND o.coupon = ? AND o.state = ?|false" })
	void columnsAreAddedOnlyWhereTheExistingIndexLeavesManyRows(long customers, long orders, String sql, boolean expected) {
		assertThat(StaticReview.review(sql, shop(customers, orders)).stream()
			.filter(issue -> issue.table() != null && issue.table().equals("orders"))
			.anyMatch(issue -> !issue.indexColumns().isEmpty())).isEqualTo(expected);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "SELECT coupon FROM orders WHERE deleted_at IS NULL ORDER BY id|false",
			"SELECT coupon FROM orders WHERE deleted_at >= ?|true", "SELECT coupon FROM orders WHERE deleted_at IS NULL AND coupon = ?|true" })
	void softDeleteFlagAloneDoesNotNarrow(String sql, boolean expected) {
		Map<String, TableInfo> schema = Map.of("orders",
				new TableInfo("orders", 1_000_000, Map.of("id", "bigint", "deleted_at", "datetime", "coupon", "varchar"),
						List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")))));

		assertThat(StaticReview.review(sql, schema).stream().anyMatch(issue -> issue.code().equals("MISSING_INDEX"))).isEqualTo(expected);
	}

	private static List<String> postgresCodes(String sql) {
		List<IndexInfo> indexes = List.of(new IndexInfo("users", "PRIMARY", true, List.of("id")),
				new IndexInfo("users", "idx_unpurged", false, List.of("deleted_at"),
						"(((status)::text = 'WITHDRAWN'::text) AND (purged_at IS NULL))"),
				new IndexInfo("users", "idx_company_unread", false, List.of("company_id"), "read_at IS NULL"),
				new IndexInfo("users", "idx_client", false, List.of("client_id"), "(client_id IS NOT NULL)"),
				new IndexInfo("users", "idx_email", false, List.of("(lower(email))")));
		TableInfo users = new TableInfo("users", 1_000_000, Map.of("id", "bigint", "status", "varchar", "purged_at", "timestamp", "deleted_at",
				"timestamp", "read_at", "timestamp", "company_id", "bigint", "client_id", "bigint", "email", "varchar"), indexes, Map.of(), false);
		return StaticReview.review(sql, Map.of("users", users), Engine.POSTGRES).stream().map(StaticIssue::code).toList();
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT u.id FROM users u WHERE u.status = 'WITHDRAWN' AND u.deleted_at <= ? AND u.purged_at IS NULL ORDER BY u.deleted_at",
			"SELECT COUNT(*) FROM users WHERE company_id = ? AND read_at IS NULL", "SELECT id FROM users WHERE client_id = ?",
			"SELECT u.id FROM users u WHERE lower(u.email) = ?",
			"SELECT u.id FROM users u WHERE u.id = ? AND NOT EXISTS (SELECT 1 FROM users r WHERE r.client_id = u.id)" })
	void postgresPartialAndExpressionIndexesAreUsed(String sql) {
		assertThat(postgresCodes(sql)).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "SELECT id FROM users WHERE status = 'ACTIVE' AND deleted_at <= ? AND purged_at IS NULL|MISSING_INDEX",
			"SELECT id FROM users WHERE company_id = ?|MISSING_INDEX", "SELECT id FROM users WHERE upper(email) = ?|FUNCTION_ON_COLUMN",
			"SELECT a.id FROM users a JOIN users b ON a.status = b.status WHERE a.company_id = ? AND b.read_at IS NULL|MISSING_INDEX" })
	void partialIndexIsIgnoredWhenConditionDiffers(String sql, String code) {
		assertThat(postgresCodes(sql)).contains(code);
	}

}
