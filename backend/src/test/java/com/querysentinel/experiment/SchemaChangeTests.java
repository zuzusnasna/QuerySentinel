package com.querysentinel.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SchemaChangeTests {

	@ParameterizedTest
	@ValueSource(strings = { "DROP INDEX idx_a ON orders", "drop index `idx_a` on `ORDERS`;",
			"CREATE INDEX a ON orders (user_id, created_at DESC)", "ALTER TABLE orders DROP INDEX a, ADD INDEX b (user_id)",
			"ALTER TABLE orders ALTER INDEX a INVISIBLE", "ALTER TABLE orders RENAME INDEX a TO b",
			"ALTER TABLE orders MODIFY COLUMN user_id VARCHAR(20) NOT NULL",
			"ALTER TABLE orders ADD COLUMN memo DECIMAL(10, 2) NULL DEFAULT 0.5, DROP COLUMN status" })
	void allowsOneSchemaChange(String ddl) {
		assertThat(SchemaChange.parse(ddl)).hasValueSatisfying(change -> {
			assertThat(change.table()).isEqualTo("orders");
			assertThat(change.ddl()).doesNotEndWith(";");
		});
	}

	@ParameterizedTest
	@ValueSource(strings = { "DROP TABLE orders", "TRUNCATE orders", "DELETE FROM orders", "ALTER TABLE orders RENAME TO x",
			"DROP INDEX a ON orders; DROP TABLE orders", "DROP INDEX a ON sample.orders", "DROP INDEX a ON orders -- x",
			"ALTER TABLE orders DROP INDEX a, RENAME TO x", "ALTER TABLE orders ADD INDEX a ((SLEEP(5)))",
			"ALTER TABLE orders ADD COLUMN a INT DEFAULT (SLEEP(5))", "ALTER TABLE orders DISCARD TABLESPACE",
			"ALTER TABLE orders ADD COLUMN a INT DEFAULT 'x' , ENGINE=CSV", "CREATE INDEX a ON orders (id) /* x */", "" })
	void rejectsEverythingElse(String ddl) {
		assertThat(SchemaChange.parse(ddl)).isEmpty();
	}

}
