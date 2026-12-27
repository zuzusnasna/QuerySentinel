package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SuggestionGuardTests {

	private static final String QUERY = "SELECT id FROM orders WHERE user_id = 1";

	private final SuggestionGuard guard = new SuggestionGuard();

	@ParameterizedTest
	@ValueSource(strings = { "CREATE INDEX idx_a ON orders (user_id)",
			"create unique index `idx_a` on `orders` (`user_id`, `created_at` DESC, memo(20))",
			"ALTER TABLE orders ADD INDEX idx_a (user_id)", "ALTER TABLE orders ADD INDEX a (id), ADD KEY b (user_id)" })
	void allowsAddingIndexToQueriedTable(String ddl) {
		assertThat(guard.check(QUERY, ddl, null)).isNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "DROP TABLE orders", "DROP INDEX idx_a ON orders", "TRUNCATE orders", "DELETE FROM orders",
			"GRANT ALL ON *.* TO x", "ALTER TABLE orders DROP COLUMN id", "ALTER TABLE orders ADD INDEX a (id), DROP COLUMN id",
			"CREATE INDEX a ON orders (id); DROP TABLE orders", "CREATE INDEX a ON orders (id) /* x */",
			"CREATE INDEX a ON orders (id) -- x", "CREATE INDEX a ON users (id)", "CREATE INDEX a ON sample.orders (id)",
			"CREATE TABLE x (id INT)", "CREATE INDEX a ON orders ((SLEEP(10)))", "" })
	void rejectsEverythingElse(String ddl) {
		assertThat(guard.check(QUERY, ddl, null)).isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "CREATE INDEX `idx_a` ON `orders` ((lower(`memo`)))", "CREATE INDEX idx_a ON orders ((UPPER(memo)))",
			"CREATE INDEX a ON orders ((TRIM(memo)))", "CREATE INDEX a ON orders ((MONTH(`created_at`)))",
			"CREATE INDEX a ON orders ((EXTRACT(MONTH FROM `created_at`)))", "CREATE INDEX a ON orders ((DATE(created_at)))" })
	void allowsIndexOnListedFunction(String ddl) {
		assertThat(guard.check(QUERY, ddl, null)).isNull();
		assertThat(SuggestionGuard.isFunctionIndex(ddl)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "CREATE INDEX a ON orders ((SLEEP(10)))", "CREATE INDEX a ON orders ((md5(memo)))",
			"CREATE INDEX a ON orders (lower(memo))", "CREATE INDEX a ON orders ((lower(memo)), id)", "CREATE INDEX a ON orders (id, (lower(memo)))",
			"CREATE UNIQUE INDEX a ON orders ((lower(memo)))", "CREATE INDEX a ON orders ((lower(upper(memo))))",
			"CREATE INDEX a ON orders ((lower(sleep(10))))", "CREATE INDEX a ON orders ((lower(memo) || 'x'))", "CREATE INDEX a ON orders ((lower('x')))",
			"CREATE INDEX a ON orders ((trim(BOTH 'x' FROM memo)))", "CREATE INDEX a ON orders ((lower((SELECT 1))))",
			"CREATE INDEX a ON orders ((lower(memo))); DROP TABLE orders", "CREATE INDEX a ON orders ((lower(memo)));\nDROP TABLE orders",
			"CREATE INDEX a ON orders ((lower(memo)))) ; DELETE FROM orders; --", "CREATE INDEX a ON orders ((lower(memo/**/)))",
			"CREATE INDEX a ON orders ((lower(memo))) WHERE pg_sleep(10) IS NULL", "CREATE INDEX a ON users ((lower(memo)))",
			"ALTER TABLE orders ADD INDEX a ((lower(memo)))" })
	void rejectsOtherExpressions(String ddl) {
		assertThat(guard.check(QUERY, ddl, null)).isNotNull();
	}

	private static final String JOINED = "SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id";

	@ParameterizedTest
	@ValueSource(strings = { "CREATE INDEX a ON orders (user_id);\nCREATE INDEX b ON items (order_id)",
			"ALTER TABLE orders ADD INDEX a (id), ADD INDEX c (user_id);\nCREATE INDEX b ON items (order_id)" })
	void allowsIndexesOnTwoQueriedTables(String ddl) {
		assertThat(guard.check(JOINED, ddl, null)).isNull();
		assertThat(guard.indexedTables(ddl)).containsExactly("orders", "items");
	}

	@ParameterizedTest
	@ValueSource(strings = { "CREATE INDEX a ON orders (id);\nCREATE INDEX b ON orders (user_id)", "CREATE INDEX a ON orders (id);\nDROP TABLE items",
			"CREATE INDEX a ON orders (id);\nCREATE INDEX b ON users (id)", "CREATE INDEX a ON orders (id);\nCREATE INDEX b ON items (id);\nCREATE INDEX c ON items (order_id)",
			"CREATE INDEX a ON orders (id);\n", ";\nCREATE INDEX a ON orders (id)", "CREATE INDEX a ON orders (id);CREATE INDEX b ON items (id)" })
	void rejectsOtherPairs(String ddl) {
		assertThat(guard.check(JOINED, ddl, null)).isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "DELETE FROM orders", "SELECT id FROM users", "SELECT id FROM orders; DELETE FROM orders",
			"SELECT id FROM orders WHERE id IN (SELECT id FROM users)", "SELECT id FROM orders FOR UPDATE" })
	void rejectsUnsafeRewrite(String sql) {
		assertThat(guard.check(QUERY, null, sql)).isNotNull();
	}

	/** 행을 넣을 때 오류가 날 수 있는 식(형변환, 늘리는 REPLACE)이나 다른 문장을 숨긴 상수는 인덱스로 받지 않는다. */
	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = {
			"CREATE INDEX i ON t ((CAST(`a` AS UNSIGNED)))",
			"CREATE INDEX i ON t ((REPLACE(`a`, 'x', 'xx')))",
			"CREATE INDEX i ON t ((CONCAT(`a`, 'x'';DROP TABLE t')))",
			"CREATE INDEX i ON t ((RIGHT(`a`, (SELECT 1))))",
			"CREATE INDEX i ON t ((LTRIM(`a`, `b`)))" })
	void rejectsUnsafeExpressionIndex(String ddl) {
		assertThat(SuggestionGuard.isFunctionIndex(ddl)).isFalse();
	}

}
