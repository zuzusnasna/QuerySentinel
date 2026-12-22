package com.querysentinel.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RedundantIndexFinderTests {

	@Test
	void findsPrefixAndKeepsOneOfIdenticalPair() {
		assertThat(redundant(index("PRIMARY", true, "id"), index("a", false, "x"), index("ab", false, "x", "y"),
				index("ab2", false, "x", "y"), index("id_x", false, "id", "x")))
			.containsExactly("a", "ab");
	}

	@Test
	void keepsUniqueConstraintAndDifferentOrder() {
		assertThat(redundant(index("PRIMARY", true, "id"), index("u", true, "x"), index("xy", false, "x", "y"),
				index("y", false, "y"), index("x_desc", false, "x DESC")))
			.isEmpty();
	}

	@Test
	void uniqueIndexIsRedundantOnlyToSameUnique() {
		assertThat(redundant(index("u1", true, "x"), index("u2", true, "x"), index("n", false, "x")))
			.containsExactly("n", "u1");
	}

	private static List<String> redundant(IndexInfo... indexes) {
		return RedundantIndexFinder.find(new TableInfo("t", 1, Map.of(), List.of(indexes)))
			.stream()
			.map(each -> each.index().name())
			.sorted()
			.toList();
	}

	private static IndexInfo index(String name, boolean unique, String... columns) {
		return new IndexInfo("t", name, unique, List.of(columns));
	}

}
