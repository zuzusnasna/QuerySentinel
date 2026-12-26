package com.querysentinel.query;

import com.querysentinel.common.InvalidSqlException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SelectParserTests {

	@ParameterizedTest
	@ValueSource(strings = { "DELETE FROM orders", "UPDATE orders SET id = 1", "DROP TABLE orders",
			"SELECT 1 FROM orders; DROP TABLE orders", "SELECT id FROM orders /*! INTO OUTFILE '/tmp/x' */",
			"SELECT id FROM orders -- x", "SELECT id FROM orders # x", "SELECT id INTO OUTFILE '/tmp/x' FROM orders",
			"SELECT id INTO @a FROM orders", "SELECT id FROM orders FOR UPDATE", "SELECT id FROM orders FOR SHARE",
			"SELECT SLEEP(10) FROM orders", "SELECT benchmark (1, 1) FROM orders", "SELECT LOAD_FILE('/etc/passwd') FROM orders",
			"SELECT pg_read_file('x') FROM orders", "SELECT `pg_sleep` (1) FROM orders", "SELECT lo_import('x') FROM orders",
			"SELECT dblink_exec('x') FROM orders", "SELECT query_to_xml('x', true, true, '') FROM orders",
			"WITH d AS (DELETE FROM orders RETURNING id) SELECT id FROM d", "SELECT id FROM orders FOR KEY SHARE",
			"SELECT id<@a FROM orders", "SELECT @@version FROM orders", "SELECT user FROM mysql.user", "SELECT user FROM `mysql`.`user`",
			"SELECT id FROM orders WHERE id IN (SELECT 1 FROM mysql.user)", "SELECT 1", "SELECT id FROM orders WHERE name = 'x",
			"not sql" })
	void rejects(String sql) {
		assertThatThrownBy(() -> SelectParser.parse(sql)).isInstanceOf(InvalidSqlException.class);
	}

	@Test
	void ignoresForbiddenTextInsideLiterals() {
		String sql = "SELECT id FROM orders WHERE memo = 'it''s -- a; DELETE @ /* \\' */ #'";
		assertThat(SelectParser.parse(sql + " ; ").sql())
			.isEqualTo("SELECT id FROM orders WHERE memo = 'it''s -- a; DELETE @ /* '' */ #'");
	}

	@Test
	void normalizesMySqlQuoting() {
		assertThat(SqlText.normalizeQuotes("a = \"it's \"\"x\"\" \\\" y\" AND b = 'c:\\\\' AND `d\"'` = 'e\\'f'"))
			.isEqualTo("a = 'it''s \"x\" \" y' AND b = 'c:\\\\' AND `d\"'` = 'e''f'");
	}

	@Test
	void collectsTablesFromJoinsAndSubqueries() {
		var parsed = SelectParser.parse("SELECT o.id FROM `Orders` o JOIN users u ON u.id = o.user_id "
				+ "WHERE EXISTS (SELECT 1 FROM order_items i WHERE i.order_id = o.id)");
		assertThat(parsed.tables()).containsExactly("order_items", "orders", "users");
	}

	@Test
	void bindsValuesAsEscapedLiterals() {
		assertThat(SqlText.bind("a = ? AND b = ? AND c = ? AND d = '?' AND e = ?",
				Arrays.asList(1, "x' OR 1=1 \\", null, true)))
			.isEqualTo("a = 1 AND b = 'x'' OR 1=1 \\\\' AND c = NULL AND d = '?' AND e = TRUE");
	}

	@Test
	void rejectsParameterCountMismatch() {
		assertThatThrownBy(() -> SqlText.bind("a = ?", List.of())).isInstanceOf(InvalidSqlException.class);
		assertThatThrownBy(() -> SqlText.bind("a = 1", List.of(1))).isInstanceOf(InvalidSqlException.class);
		assertThatThrownBy(() -> SqlText.bind("a = ?", List.of(List.of(1)))).isInstanceOf(InvalidSqlException.class);
	}

}
