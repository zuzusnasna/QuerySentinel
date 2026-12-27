package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.IndexInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

class AppliedFixesTests {

	private static final String TWO = "ALTER TABLE `orders` ADD INDEX `a` (`user_id`, `created_at` DESC), ADD INDEX `b` (`memo`(20))";

	@Test
	void everyIndexOfTheFixMustExist() {
		IndexInfo first = index("orders", "user_id", "created_at DESC");
		IndexInfo second = index("orders", "memo(20)", "id");
		assertThat(AppliedFixes.hasIndexes(TWO, List.of(first, second))).isTrue();
		assertThat(AppliedFixes.hasIndexes(TWO, List.of(first))).isFalse();
		assertThat(AppliedFixes.hasIndexes(TWO, List.of(first, index("users", "memo(20)")))).isFalse();
	}

	@Test
	void indexesOnBothTablesMustExist() {
		String ddl = "CREATE INDEX `a` ON `orders` (`user_id`);\nCREATE INDEX `b` ON `items` (`order_id`)";
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "user_id"), index("items", "order_id")))).isTrue();
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "user_id")))).isFalse();
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "user_id"), index("orders", "order_id")))).isFalse();
	}

	@Test
	void indexWithAnotherNameCounts() {
		String ddl = "CREATE UNIQUE INDEX `idx` ON `orders` (`user_id`)";
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "user_id")))).isTrue();
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "id", "user_id")))).isFalse();
	}

	/** 식은 DB마다 다르게 저장해 이름으로 찾는다. 못 찾으면 적용하지 않은 것이다. */
	@Test
	void functionIndexIsFoundByName() {
		String ddl = "CREATE INDEX `renamed` ON `orders` ((lower(`memo`)))";
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("orders", "(expression)")))).isTrue();
		assertThat(AppliedFixes.hasIndexes(ddl, List.of())).isFalse();
		assertThat(AppliedFixes.hasIndexes(ddl, List.of(index("users", "(expression)")))).isFalse();
	}

	private static IndexInfo index(String table, String... columns) {
		return new IndexInfo(table, "renamed", false, List.of(columns));
	}

}
