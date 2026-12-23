package com.querysentinel.measure;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** pg_catalog에서 테이블, 컬럼, 인덱스를 읽어 MySQL에서 읽은 것과 같은 모양으로 만든다. */
public final class PostgresSchema {

	private static final String TABLE = "FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace ";

	private static final String TABLES_ASKED = "WHERE n.nspname = ? AND t.relkind IN ('r', 'p') AND lower(t.relname) = ANY (?) ";

	private PostgresSchema() {
	}

	static Map<String, TableInfo> read(Connection connection, String schema, Collection<String> tables) throws SQLException {
		Map<String, Long> rows = new HashMap<>();
		Map<String, Map<String, String>> columns = new HashMap<>();
		Map<String, Map<String, IndexInfo>> indexes = new HashMap<>();
		// ANALYZE를 한 번도 하지 않은 테이블은 reltuples가 -1이다
		each(connection, "SELECT lower(t.relname), CASE WHEN t.reltuples < 0 THEN coalesce(pg_stat_get_live_tuples(t.oid), 0) "
				+ "ELSE t.reltuples END::bigint " + TABLE + TABLES_ASKED, schema, tables,
				rs -> rows.put(rs.getString(1), rs.getLong(2)));
		each(connection, "SELECT lower(t.relname), lower(a.attname), format_type(a.atttypid, NULL) " + TABLE
				+ "JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum > 0 AND NOT a.attisdropped " + TABLES_ASKED
				+ "ORDER BY t.relname, a.attnum", schema, tables,
				rs -> columns.computeIfAbsent(rs.getString(1), table -> new LinkedHashMap<>())
					.put(rs.getString(2), type(rs.getString(3))));
		each(connection, "SELECT lower(t.relname), CASE WHEN i.indisprimary THEN 'PRIMARY' ELSE x.relname END, i.indisunique, "
				+ "pg_get_expr(i.indpred, i.indrelid), lower(a.attname), (i.indoption[k.at - 1] & 1) = 1, pg_get_indexdef(i.indexrelid, k.at::int, true) " + TABLE
				+ "JOIN pg_index i ON i.indrelid = t.oid AND i.indisvalid JOIN pg_class x ON x.oid = i.indexrelid "
				+ "JOIN pg_am m ON m.oid = x.relam AND m.amname = 'btree' "
				+ "CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY k(num, at) "
				+ "LEFT JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.num " + TABLES_ASKED
				+ "AND k.at <= i.indnkeyatts ORDER BY t.relname, x.relname, k.at", schema, tables, rs -> {
					String table = rs.getString(1);
					String name = rs.getString(2);
					String partial = rs.getString(4);
					boolean unique = rs.getBoolean(3) && partial == null;
					String column = rs.getString(5) == null ? "(" + expression(rs.getString(7)) + ")" : rs.getString(5);
					indexes.computeIfAbsent(table, key -> new LinkedHashMap<>())
						.computeIfAbsent(name, key -> new IndexInfo(table, key, unique, new ArrayList<>(), partial))
						.columns()
						.add(rs.getBoolean(6) ? column + " DESC" : column);
				});
		Map<String, TableInfo> result = new LinkedHashMap<>();
		for (String asked : tables) {
			String table = asked.toLowerCase(Locale.ROOT);
			if (rows.containsKey(table)) {
				result.put(asked, new TableInfo(asked, rows.get(table), columns.getOrDefault(table, Map.of()),
						List.copyOf(indexes.getOrDefault(table, Map.of()).values()), Map.of(), false));
			}
		}
		return result;
	}

	static List<String> tableNames(Connection connection, String schema) throws SQLException {
		List<String> names = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT t.relname " + TABLE
				+ "WHERE n.nspname = ? AND t.relkind IN ('r', 'p') AND NOT t.relispartition "
				+ "AND has_table_privilege(t.oid, 'SELECT') ORDER BY t.relname")) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/** 실행 계획에 나오는 기본 키 인덱스의 실제 이름들 */
	static Set<String> primaryNames(Connection connection, String schema) throws SQLException {
		Set<String> names = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT x.relname " + TABLE
				+ "JOIN pg_index i ON i.indrelid = t.oid AND i.indisprimary JOIN pg_class x ON x.oid = i.indexrelid WHERE n.nspname = ?")) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/** 규칙이 아는 이름으로 바꾼다. btree 인덱스를 만들 수 없는 타입은 모두 json이나 geometry로 본다. */
	public static String type(String type) {
		String name = type.toLowerCase(Locale.ROOT).replaceAll("\\s*\\(.*?\\)", "").strip();
		if (name.endsWith("[]")) {
			return "json";
		}
		if (name.startsWith("timestamp")) {
			return "timestamp";
		}
		return switch (name) {
			case "integer", "int4", "serial", "serial4" -> "int";
			case "int8", "bigserial", "serial8" -> "bigint";
			case "int2", "smallserial" -> "smallint";
			case "character varying", "text", "citext" -> "varchar";
			case "character", "bpchar" -> "char";
			case "numeric" -> "decimal";
			case "boolean", "bool" -> "tinyint";
			case "bytea" -> "blob";
			case "double precision", "float8" -> "double";
			case "jsonb", "xml", "tsvector" -> "json";
			case "point", "polygon", "box", "path", "circle", "line", "lseg", "geography", "vector" -> "geometry";
			default -> name;
		};
	}

	/** 형변환, 따옴표, 별칭, 이름만 감싼 괄호를 빼서 쿼리의 식과 비교할 수 있게 한다. 예: {@code lower((email)::text)} → {@code lower(email)} */
	public static String expression(String expression) {
		return expression.toLowerCase(Locale.ROOT)
			.replaceAll("::[a-z ]+(\\(\\d+\\))?", "")
			.replaceAll("[`\"\\s]", "")
			.replaceAll("\\b\\w+\\.", "")
			.replaceAll("(?<![\\w])\\((\\w+)\\)", "$1");
	}

	private interface Row {

		void read(ResultSet rs) throws SQLException;

	}

	private static void each(Connection connection, String sql, String schema, Collection<String> tables, Row row)
			throws SQLException {
		Array names = connection.createArrayOf("text",
				tables.stream().map(table -> table.toLowerCase(Locale.ROOT)).toArray(String[]::new));
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			statement.setArray(2, names);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					row.read(rs);
				}
			}
		}
	}

}
