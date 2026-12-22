package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticReview;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CREATE TABLE, CREATE INDEX, ALTER TABLE을 차례로 적용해 스키마를 만든다. DB에서 실행하지 않는다. */
final class SchemaScript {

	private static final String NAME = "([`\"\\w$.]+)";

	private static final Pattern CREATE_TABLE = compile("CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?" + NAME + "\\s*\\(");

	private static final Pattern CREATE_INDEX = compile("CREATE\\s+(UNIQUE\\s+)?INDEX\\s+" + NAME + "\\s+(?:USING\\s+\\w+\\s+)?ON\\s+" + NAME + "\\s*\\(");

	private static final Pattern DROP_INDEX = compile("DROP\\s+INDEX\\s+" + NAME + "\\s+ON\\s+" + NAME);

	private static final Pattern DROP_TABLE = compile("DROP\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?" + NAME);

	private static final Pattern ALTER = compile("ALTER\\s+TABLE\\s+" + NAME + "\\s+");

	private static final Pattern ALTER_DROP = compile("DROP\\s+(INDEX|KEY|COLUMN)?\\s*" + NAME + "\\s*");

	private static final Pattern PRIMARY = compile("(?:CONSTRAINT\\s+(?:" + NAME + "\\s+)?)?PRIMARY\\s+KEY\\s*(?:USING\\s+\\w+\\s*)?\\(");

	private static final Pattern KEY = compile("(?:CONSTRAINT\\s+(?:[`\"\\w$]+\\s+)?)?(UNIQUE\\s*(?:INDEX|KEY)?|INDEX|KEY)\\s*(?:(?!USING\\b)"
			+ NAME + "\\s*)?(?:USING\\s+\\w+\\s*)?\\(");

	private static final Pattern FOREIGN = compile("(?:CONSTRAINT\\s+(?:" + NAME + "\\s+)?)?FOREIGN\\s+KEY\\s*(?:[`\"\\w$]+\\s*)?\\(");

	private static final Pattern OTHER = compile("(?:FULLTEXT|SPATIAL|CHECK|CONSTRAINT|LIKE)\\b");

	private static final Pattern COLUMN = compile(NAME + "\\s+(\\w+)");

	private static final class Table {

		private final Map<String, String> columns = new LinkedHashMap<>();

		private final Map<String, IndexInfo> indexes = new LinkedHashMap<>();

		/** InnoDB는 외래 키 컬럼에 인덱스가 없으면 스스로 만든다 */
		private final List<List<String>> foreignKeys = new ArrayList<>();

	}

	private final Map<String, Table> tables = new LinkedHashMap<>();

	/** 스키마를 바꾸는 문장이면 적용한다. 다른 문장은 무시한다. */
	void apply(String sql) {
		Matcher create = CREATE_TABLE.matcher(sql);
		if (create.lookingAt()) {
			int end = SqlScript.closing(sql, create.end() - 1);
			if (end > 0) {
				Table table = new Table();
				String name = name(create.group(1));
				SqlScript.items(sql.substring(create.end(), end)).forEach(item -> add(name, table, item));
				tables.put(name, table);
			}
			return;
		}
		Matcher index = CREATE_INDEX.matcher(sql);
		if (index.lookingAt() && tables.containsKey(name(index.group(3)))) {
			addIndex(name(index.group(3)), tables.get(name(index.group(3))), name(index.group(2)), index.group(1) != null, sql,
					index.end() - 1);
			return;
		}
		Matcher dropIndex = DROP_INDEX.matcher(sql);
		if (dropIndex.lookingAt() && tables.containsKey(name(dropIndex.group(2)))) {
			tables.get(name(dropIndex.group(2))).indexes.remove(name(dropIndex.group(1)));
			return;
		}
		Matcher dropTable = DROP_TABLE.matcher(sql);
		if (dropTable.lookingAt()) {
			tables.remove(name(dropTable.group(1)));
			return;
		}
		Matcher alter = ALTER.matcher(sql);
		if (alter.lookingAt() && tables.containsKey(name(alter.group(1)))) {
			String name = name(alter.group(1));
			SqlScript.items(sql.substring(alter.end())).forEach(action -> alter(name, tables.get(name), action));
		}
	}

	private static void alter(String name, Table table, String action) {
		Matcher drop = ALTER_DROP.matcher(action);
		if (action.regionMatches(true, 0, "ADD", 0, 3)) {
			String item = action.substring(3).strip().replaceFirst("(?i)^COLUMN\\s+(IF\\s+NOT\\s+EXISTS\\s+)?", "");
			if (item.startsWith("(") && item.endsWith(")")) {
				SqlScript.items(item.substring(1, item.length() - 1)).forEach(each -> add(name, table, each));
			}
			else {
				add(name, table, item);
			}
		}
		else if (drop.matches()) {
			String dropped = name(drop.group(2));
			if (drop.group(1) == null || drop.group(1).equalsIgnoreCase("COLUMN")) {
				table.columns.remove(dropped);
				table.indexes.values().removeIf(index -> index.columns().equals(List.of(dropped)));
			}
			else {
				table.indexes.remove(dropped);
			}
		}
	}

	private static void add(String name, Table table, String item) {
		Matcher primary = PRIMARY.matcher(item);
		Matcher foreign = FOREIGN.matcher(item);
		Matcher key = KEY.matcher(item);
		Matcher column = COLUMN.matcher(item);
		if (primary.lookingAt()) {
			addIndex(name, table, "PRIMARY", true, item, primary.end() - 1);
		}
		else if (foreign.lookingAt()) {
			table.foreignKeys.add(columns(item, foreign.end() - 1));
		}
		else if (key.lookingAt()) {
			List<String> columns = columns(item, key.end() - 1);
			addIndex(name, table, key.group(2) == null ? columns.getFirst() : name(key.group(2)),
					key.group(1).toUpperCase(Locale.ROOT).startsWith("UNIQUE"), item, key.end() - 1);
		}
		else if (!OTHER.matcher(item).lookingAt() && column.lookingAt()) {
			String columnName = name(column.group(1));
			table.columns.put(columnName, type(column.group(2)));
			String rest = item.substring(column.end()).toUpperCase(Locale.ROOT);
			if (rest.contains("PRIMARY KEY")) {
				table.indexes.put("PRIMARY", new IndexInfo(name, "PRIMARY", true, List.of(columnName)));
			}
			else if (rest.matches("(?s).*\\bUNIQUE\\b.*")) {
				table.indexes.put(columnName, new IndexInfo(name, columnName, true, List.of(columnName)));
			}
		}
	}

	private static void addIndex(String table, Table owner, String name, boolean unique, String sql, int open) {
		List<String> columns = columns(sql, open);
		if (!columns.isEmpty()) {
			owner.indexes.put(name, new IndexInfo(table, name, unique, columns));
		}
	}

	/** SchemaReader와 같은 표기로 쓴다: 앞부분 인덱스는 {@code name(10)}, 내림차순은 {@code name DESC} */
	private static List<String> columns(String sql, int open) {
		int end = SqlScript.closing(sql, open);
		return end < 0 ? List.of() : SqlScript.items(sql.substring(open + 1, end)).stream().map(item -> {
			if (item.startsWith("(")) {
				return "(expression)";
			}
			String column = item.replaceAll("[`\"]", "").toLowerCase(Locale.ROOT).replaceAll("\\s*\\(\\s*(\\d+)\\s*\\)", "($1)");
			return column.replaceAll("\\s+asc$", "").replaceAll("\\s+desc$", " DESC");
		}).toList();
	}

	Map<String, TableInfo> tables() {
		Map<String, TableInfo> result = new LinkedHashMap<>();
		tables.forEach((name, table) -> {
			List<IndexInfo> indexes = new ArrayList<>(table.indexes.values());
			for (List<String> columns : table.foreignKeys) {
				if (indexes.stream().noneMatch(index -> index.startsWith(columns))) {
					indexes.add(new IndexInfo(name, "fk_" + String.join("_", columns), false, columns));
				}
			}
			result.put(name, new TableInfo(name, StaticReview.UNKNOWN_ROWS, table.columns, indexes));
		});
		return result;
	}

	private static String type(String type) {
		String lower = type.toLowerCase(Locale.ROOT);
		return switch (lower) {
			case "integer", "serial" -> "int";
			case "numeric", "dec" -> "decimal";
			case "bool", "boolean" -> "tinyint";
			case "bigserial" -> "bigint";
			default -> lower;
		};
	}

	private static String name(String identifier) {
		String plain = identifier.replaceAll("[`\"]", "");
		return plain.substring(plain.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
	}

	private static Pattern compile(String regex) {
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
	}

}
