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
	@ValueSource(strings = { "DELETE FROM orders", "SELECT id FROM users", "SELECT id FROM orders; DELETE FROM orders",
			"SELECT id FROM orders WHERE id IN (SELECT id FROM users)", "SELECT id FROM orders FOR UPDATE" })
	void rejectsUnsafeRewrite(String sql) {
		assertThat(guard.check(QUERY, null, sql)).isNotNull();
	}

}
