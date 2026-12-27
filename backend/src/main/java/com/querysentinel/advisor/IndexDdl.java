package com.querysentinel.advisor;

import java.util.Map;
import com.querysentinel.common.DdlSyntax;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** CREATE INDEX 문을 만든다. */
final class IndexDdl {

	private static final int MAX_NAME_LENGTH = 64;

	private static final Pattern LAST_COLUMN = Pattern.compile("`([^`]+)`\\)$");

	private IndexDdl() {
	}

	/** columns의 각 항목은 컬럼 이름이고, 내림차순이면 뒤에 {@code " DESC"}가 붙는다. */
	static String create(TableInfo table, List<String> columns) {
		return create(false, uniqueName(table, columns), table.name(), columns);
	}

	/** 식 하나로 만드는 인덱스. 식은 {@code lower(`email`)}처럼 {@code DdlSyntax}가 받는 모양이어야 한다. */
	static String createOnExpression(TableInfo table, String function, String column, String expression) {
		return "CREATE INDEX `" + uniqueName(table, List.of(function, column)) + "` ON `" + table.name() + "` ((" + expression + "))";
	}

	/** 같은 테이블에 인덱스 여러 개를 한 문장으로 더한다. */
	static String addAll(TableInfo table, List<List<String>> indexes) {
		return "ALTER TABLE `" + table.name() + "` " + indexes.stream()
			.map(columns -> "ADD INDEX `" + uniqueName(table, columns) + "` " + columnList(columns))
			.collect(Collectors.joining(", "));
	}

	/**
	 * PostgreSQL은 C 콜레이션이 아니면 보통 인덱스를 {@code LIKE '앞부분%'}에 쓰지 못한다. 마지막 컬럼을 LIKE로 찾으면
	 * 글자 순서로 비교하는 연산자 클래스를 붙인다.
	 */
	static String forPostgresLike(String ddl, String sql, TableInfo table) {
		Matcher last = LAST_COLUMN.matcher(ddl == null ? "" : ddl);
		if (table == null || !last.find() || !Set.of("varchar", "char").contains(table.columns().getOrDefault(last.group(1), ""))) {
			return ddl;
		}
		String type = table.columns().get(last.group(1)).equals("char") ? "bpchar" : "text";
		return isLiked(last.group(1), sql) ? ddl.substring(0, last.end(1) + 1) + " " + type + "_pattern_ops)" : ddl;
	}

	/** 문장마다 그 테이블의 컬럼 타입을 본다. 인덱스 추가가 아닌 문장은 그대로 둔다. */
	static String forPostgresLike(String ddl, String sql, Map<String, TableInfo> schema) {
		SuggestionGuard guard = new SuggestionGuard();
		return DdlSyntax.statements(ddl).stream().map(each -> {
			String table = guard.indexedTable(each);
			return table == null ? each : forPostgresLike(each, sql, schema.get(table));
		}).collect(Collectors.joining(";\n"));
	}

	static boolean isLiked(String column, String sql) {
		return Pattern.compile("(?<![\\w$])`?" + Pattern.quote(column) + "`?\\s+LIKE\\b", Pattern.CASE_INSENSITIVE).matcher(sql).find();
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
