package com.querysentinel.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EngineTests {

	@Test
	void postgresSqlSurvivesRoundTrip() {
		String sql = "SELECT \"order\", 'C:\\tmp', 'it''s' FROM orders WHERE memo = 'a\\'";
		String read = Engine.POSTGRES.read(sql);
		assertThat(read).isEqualTo("SELECT `order`, 'C:\\\\tmp', 'it''s' FROM orders WHERE memo = 'a\\\\'");
		assertThat(Engine.POSTGRES.write(read)).isEqualTo(sql);
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT `id` FROM t", "SELECT $$a$$", "SELECT $x$a$x$", "SELECT E'a\\'b'", "SELECT U&'a'", "SELECT 'a",
			"SELECT \"a`b\" FROM t", "SELECT \"\" FROM t" })
	void ambiguousPostgresQuotingIsRejected(String sql) {
		assertThatThrownBy(() -> Engine.POSTGRES.read(sql)).isInstanceOf(InvalidSqlException.class);
	}

	@Test
	void indexStatementsBecomePostgresSyntax() {
		assertThat(Engine.POSTGRES.ddl("DROP INDEX `a` ON `t`")).containsExactly("DROP INDEX \"a\"");
		assertThat(Engine.POSTGRES.ddl("ALTER TABLE `t` ADD INDEX `a` (`x`, `y`), DROP INDEX `b`, RENAME INDEX `c` TO `d`"))
			.containsExactly("CREATE INDEX \"a\" ON \"t\" (\"x\", \"y\")", "DROP INDEX \"b\"", "ALTER INDEX \"c\" RENAME TO \"d\"");
		assertThatThrownBy(() -> Engine.POSTGRES.ddl("ALTER TABLE `t` ALTER INDEX `a` INVISIBLE")).isInstanceOf(InvalidSqlException.class);
	}

	@Test
	void twoStatementsAreRunOneAtATime() {
		String two = "CREATE INDEX `a` ON `t` (`x`);\nCREATE INDEX `b` ON `u` (`y`)";
		assertThat(Engine.MYSQL.ddl(two)).containsExactly("CREATE INDEX `a` ON `t` (`x`)", "CREATE INDEX `b` ON `u` (`y`)");
		assertThat(Engine.POSTGRES.ddl(two)).containsExactly("CREATE INDEX \"a\" ON \"t\" (\"x\")", "CREATE INDEX \"b\" ON \"u\" (\"y\")");
		assertThat(Engine.MYSQL.showDdl(two)).isEqualTo(two);
	}

	@Test
	void mysqlIsLeftAlone() {
		String sql = "SELECT `a`, \"b\" FROM t WHERE c = 'x\\'y'";
		assertThat(Engine.MYSQL.write(Engine.MYSQL.read(sql))).isEqualTo(sql);
		assertThat(Engine.MYSQL.showDdl("DROP INDEX `a` ON `t`")).isEqualTo("DROP INDEX `a` ON `t`");
	}

}
