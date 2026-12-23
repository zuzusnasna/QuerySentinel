package com.querysentinel.advisor;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.stream.Collectors;

/** CREATE INDEX 문을 만든다. */
final class IndexDdl {

	private static final int MAX_NAME_LENGTH = 64;

	private IndexDdl() {
	}

	/** columns의 각 항목은 컬럼 이름이고, 내림차순이면 뒤에 {@code " DESC"}가 붙는다. */
	static String create(TableInfo table, List<String> columns) {
		return create(false, uniqueName(table, columns), table.name(), columns);
	}

	/** 같은 테이블에 인덱스 여러 개를 한 문장으로 더한다. */
	static String addAll(TableInfo table, List<List<String>> indexes) {
		return "ALTER TABLE `" + table.name() + "` " + indexes.stream()
			.map(columns -> "ADD INDEX `" + uniqueName(table, columns) + "` " + columnList(columns))
			.collect(Collectors.joining(", "));
	}

	static String recreate(IndexInfo index) {
		return create(index.unique(), index.name(), index.table(), index.columns());
	}

	private static String create(boolean unique, String name, String table, List<String> columns) {
		return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX `" + name + "` ON `" + table + "` " + columnList(columns);
	}

	private static String columnList(List<String> columns) {
		return columns.stream().map(IndexDdl::quoteColumn).collect(Collectors.joining(", ", "(", ")"));
	}

	private static String quoteColumn(String column) {
		int end = column.length();
		for (String suffix : List.of(" ", "(")) {
			int at = column.indexOf(suffix);
			if (at > 0) {
				end = Math.min(end, at);
			}
		}
		return "`" + column.substring(0, end) + "`" + column.substring(end);
	}

	private static String uniqueName(TableInfo table, List<String> columns) {
		String base = "idx_" + table.name() + "_"
				+ columns.stream().map(column -> column.replaceAll("\\W.*", "")).collect(Collectors.joining("_"));
		base = base.substring(0, Math.min(base.length(), MAX_NAME_LENGTH - 3));
		String name = base;
		for (int i = 2; nameExists(table, name); i++) {
			name = base + "_" + i;
		}
		return name;
	}

	private static boolean nameExists(TableInfo table, String name) {
		return table.indexes().stream().anyMatch(index -> index.name().equalsIgnoreCase(name));
	}

}
