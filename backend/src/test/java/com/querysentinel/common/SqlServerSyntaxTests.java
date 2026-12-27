package com.querysentinel.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SqlServerSyntaxTests {

	@Test
	void namesAndStringsSurviveTheRoundTrip() {
		String sql = "SELECT TOP 5 [order] FROM \"orders\" WHERE [order] LIKE N'[a-z]\\%''s'";
		String internal = Engine.SQLSERVER.read(sql);
		assertThat(internal).startsWith("SELECT TOP 5 `order` FROM `orders`");
		assertThat(Engine.SQLSERVER.write(internal)).isEqualTo("SELECT TOP 5 [order] FROM [orders] WHERE [order] LIKE N'[a-z]\\%''s'");
	}

	@Test
	void addIndexBecomesCreateIndex() {
		assertThat(Engine.SQLSERVER.ddl("ALTER TABLE `orders` ADD INDEX `a` (`user_id`), ADD INDEX `b` (`amount`, `id` DESC)"))
			.containsExactly("CREATE INDEX [a] ON [orders] ([user_id])", "CREATE INDEX [b] ON [orders] ([amount], [id] DESC)");
		assertThat(Engine.SQLSERVER.ddl("ALTER TABLE `orders` DROP INDEX `a`")).containsExactly("DROP INDEX [a] ON [orders]");
	}

	/** 낱말이 이름이나 문자열 안에 있으면 문장이 아니다. */
	@Test
	void statementWordsAreBlockedOnlyOutsideQuotes() {
		Engine.SQLSERVER.read("SELECT [update], 'drop table' FROM orders");
		assertThatThrownBy(() -> Engine.SQLSERVER.read("SELECT id FROM orders delete from orders"))
			.isInstanceOf(InvalidSqlException.class);
	}

}
