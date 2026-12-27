package com.querysentinel.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OracleSyntaxTests {

	@Test
	void namesFoldToUpperCaseAndStringsSurvive() {
		String internal = Engine.ORACLE.read("SELECT \"ID\" FROM orders WHERE memo = 'a\\b''c'");
		assertThat(internal).startsWith("SELECT `id` FROM orders");
		assertThat(Engine.ORACLE.write(internal)).isEqualTo("SELECT \"ID\" FROM orders WHERE memo = 'a\\b''c'");
	}

	@Test
	void indexChangesBecomeStandaloneStatements() {
		assertThat(Engine.ORACLE.ddl("ALTER TABLE `orders` ADD INDEX `a` (`user_id`), DROP INDEX `b`"))
			.containsExactly("CREATE INDEX \"A\" ON \"ORDERS\" (\"USER_ID\")", "DROP INDEX \"B\"");
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT dbms_random.value FROM orders", "SELECT id FROM orders FOR UPDATE",
			"SELECT id FROM orders@other", "SELECT q'[a']' FROM orders", "SELECT HTTPURITYPE('http://x').getclob() FROM orders",
			"SELECT \"mixedCase\" FROM orders", "WITH FUNCTION f RETURN number IS BEGIN RETURN 1; END; SELECT f FROM orders" })
	void unsafeOrUnsupportedIsRejected(String sql) {
		assertThatThrownBy(() -> Engine.ORACLE.read(sql)).isInstanceOf(InvalidSqlException.class);
	}

}
