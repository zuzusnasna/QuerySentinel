package com.querysentinel.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TableReadersTests {

	private static final IndexInfo PRIMARY = new IndexInfo("orders", "PRIMARY", true, List.of("id"));

	private static final IndexInfo BY_USER = new IndexInfo("orders", "idx_user", false, List.of("user_id"));

	@Test
	void findsTheIndexThatTheBaselineUsedAndTheScanThatReplacedIt() {
		TableReaders readers = new TableReaders(List.of(reader("SELECT id FROM orders WHERE user_id = 1", Set.of("orders"),
				measured(row("orders", "ref", "idx_user"), PRIMARY, BY_USER), measured(row("orders", "ALL", null), PRIMARY))));

		assertThat(readers.missing(table("orders", PRIMARY))).containsExactly(Map.entry(BY_USER, List.of("q")));
		assertThat(readers.missing(table("orders", PRIMARY, BY_USER))).isEmpty();
		assertThat(readers.scanning("orders")).containsExactly("q");
		assertThat(readers.using(BY_USER)).isEmpty();
	}

	@Test
	void resolvesAliasesToTheScannedTable() {
		Measurement scan = measured(row("u", "ALL", null));
		TableReaders readers = new TableReaders(List.of(reader("SELECT 1 FROM orders o JOIN `users` AS u ON u.id = o.user_id",
				Set.of("orders", "users"), scan, scan)));

		assertThat(readers.scanning("users")).containsExactly("q");
		assertThat(readers.scanning("orders")).isEmpty();
		assertThat(readers.of("orders")).containsExactly("q");
	}

	@Test
	void unmeasuredQueryOnlyBelongsToItsTable() {
		TableReaders readers = new TableReaders(List.of(reader("SELECT id FROM orders", Set.of("orders"), null, null)));

		assertThat(readers.of("orders")).containsExactly("q");
		assertThat(readers.scanning("orders")).isEmpty();
		assertThat(readers.missing(table("orders"))).isEmpty();
	}

	private static TableReaders.Reader reader(String sql, Set<String> tables, Measurement baseline, Measurement latest) {
		return new TableReaders.Reader("q", sql, tables, baseline, latest);
	}

	private static Measurement measured(PlanRow row, IndexInfo... indexes) {
		return new Measurement(1L, Kind.CURRENT, new MeasuredValues(1, 1, 1, List.of(row), null, List.of(indexes), 5));
	}

	private static PlanRow row(String table, String accessType, String key) {
		return new PlanRow("SIMPLE", table, accessType, null, key, 1L, 100.0, null);
	}

	private static TableInfo table(String name, IndexInfo... indexes) {
		return new TableInfo(name, 1, Map.of(), List.of(indexes));
	}

}
