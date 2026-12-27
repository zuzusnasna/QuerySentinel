package com.querysentinel.measure;

import com.querysentinel.common.Engine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** MySQL은 information_schema에서, PostgreSQL은 {@link PostgresSchema}로 테이블, 컬럼, 인덱스를 읽는다. 뷰나 없는 테이블은 결과에서 빠진다. */
@Component
public class SchemaReader {

	public Map<String, TableInfo> read(Connection connection, String schema, Collection<String> tables)
			throws SQLException {
		if (tables.isEmpty()) {
			return Map.of();
		}
		if (Engine.of(connection) == Engine.POSTGRES) {
			return PostgresSchema.read(connection, schema, tables);
		}
		if (Engine.of(connection) == Engine.SQLSERVER) {
			return SqlServerSchema.read(connection, schema, tables);
		}
		if (Engine.of(connection) == Engine.ORACLE) {
			return OracleSchema.read(connection, schema, tables);
		}
		// 테이블마다 나눠 물으면 왕복이 테이블 수의 세 배가 되므로 한 번에 읽는다
		Map<String, Long> rows = new HashMap<>();
		Map<String, Map<String, String>> columns = new HashMap<>();
		Map<String, Map<String, String>> generated = new HashMap<>();
		Map<String, Set<String>> ignoringCase = new HashMap<>();
		Map<String, Map<String, IndexInfo>> indexes = new HashMap<>();
		each(connection, "SELECT TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE' AND TABLE_NAME IN ", schema, tables, "",
				rs -> rows.put(rs.getString(1), rs.getLong(2)));
		each(connection, "SELECT TABLE_NAME, COLUMN_NAME, DATA_TYPE, GENERATION_EXPRESSION, COLLATION_NAME FROM information_schema.COLUMNS "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME IN ", schema, tables, " ORDER BY TABLE_NAME, ORDINAL_POSITION",
				rs -> {
					String column = rs.getString(2).toLowerCase(Locale.ROOT);
					columns.computeIfAbsent(rs.getString(1), table -> new LinkedHashMap<>()).put(column, rs.getString(3).toLowerCase(Locale.ROOT));
					if (rs.getString(4) != null && !rs.getString(4).isEmpty()) {
						generated.computeIfAbsent(rs.getString(1), table -> new HashMap<>()).put(column, rs.getString(4));
					}
					if (rs.getString(5) != null && rs.getString(5).endsWith("_ci")) {
						ignoringCase.computeIfAbsent(rs.getString(1), table -> new HashSet<>()).add(column);
					}
				});
		String visible = Engine.of(connection) == Engine.MARIADB ? "IGNORED = 'NO'" : "IS_VISIBLE = 'YES'";
		each(connection, "SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, COLUMN_NAME, SUB_PART, COLLATION "
				+ "FROM information_schema.STATISTICS WHERE INDEX_TYPE = 'BTREE' AND " + visible + " "
				+ "AND TABLE_SCHEMA = ? AND TABLE_NAME IN ", schema, tables, " ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX",
				rs -> {
					String table = rs.getString(1);
					String name = rs.getString(2);
					boolean unique = rs.getInt(3) == 0;
					indexes.computeIfAbsent(table, key -> new LinkedHashMap<>())
						.computeIfAbsent(name, key -> new IndexInfo(table, key, unique, new ArrayList<>()))
						.columns()
						.add(columnLabel(rs));
				});
		Map<String, TableInfo> result = new LinkedHashMap<>();
		for (String asked : tables) {
			// 대소문자를 가리지 않는 서버에서는 DB가 돌려준 이름이 물은 이름과 다를 수 있다
			String table = rows.containsKey(asked) ? asked
					: rows.keySet().stream().filter(asked::equalsIgnoreCase).findFirst().orElse(null);
			if (table != null) {
				result.put(asked, new TableInfo(asked, rows.get(table), columns.getOrDefault(table, Map.of()),
						indexes.getOrDefault(table, Map.of())
							.values()
							.stream()
							.map(index -> new IndexInfo(asked, index.name(), index.unique(), index.columns()))
							.toList(),
						generated.getOrDefault(table, Map.of()), true, ignoringCase.getOrDefault(table, Set.of())));
			}
		}
		return result;
	}

	/** 함수 인덱스는 COLUMN_NAME이 NULL이고, 앞부분 인덱스(SUB_PART)는 전체 컬럼 인덱스와 같지 않다. */
	private static String columnLabel(ResultSet rs) throws SQLException {
		String column = rs.getString(4);
		String label = column == null ? "(expression)" : column.toLowerCase(Locale.ROOT);
		if (rs.getObject(5) != null) {
			label += "(" + rs.getInt(5) + ")";
		}
		return "D".equals(rs.getString(6)) ? label + " DESC" : label;
	}

	private interface Row {

		void read(ResultSet rs) throws SQLException;

	}

	private static void each(Connection connection, String select, String schema, Collection<String> tables, String order,
			Row row) throws SQLException {
		String marks = String.join(", ", Collections.nCopies(tables.size(), "?"));
		try (PreparedStatement statement = connection.prepareStatement(select + "(" + marks + ")" + order)) {
			statement.setString(1, schema);
			int at = 2;
			for (String table : tables) {
				statement.setString(at++, table);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					row.read(rs);
				}
			}
		}
	}

	public List<String> tableNames(Connection connection, String schema) throws SQLException {
		if (Engine.of(connection) == Engine.POSTGRES) {
			return PostgresSchema.tableNames(connection, schema);
		}
		if (Engine.of(connection) == Engine.SQLSERVER) {
			return SqlServerSchema.tableNames(connection, schema);
		}
		if (Engine.of(connection) == Engine.ORACLE) {
			return OracleSchema.tableNames(connection, schema);
		}
		String sql = "SELECT TABLE_NAME FROM information_schema.TABLES "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME";
		List<String> names = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/** 숨겨 둔(INVISIBLE) 인덱스. 옵티마이저가 쓰지 않으므로 read의 결과에는 없다. 테이블 이름 → 인덱스 이름들 */
	public Map<String, List<String>> hiddenIndexes(Connection connection, String schema) throws SQLException {
		if (!Engine.of(connection).isMysql()) {
			return Map.of();
		}
		String sql = "SELECT DISTINCT TABLE_NAME, INDEX_NAME FROM information_schema.STATISTICS "
				+ "WHERE TABLE_SCHEMA = ? AND " + (Engine.of(connection) == Engine.MARIADB ? "IGNORED = 'YES'" : "IS_VISIBLE = 'NO'")
				+ " ORDER BY TABLE_NAME, INDEX_NAME";
		Map<String, List<String>> hidden = new LinkedHashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					hidden.computeIfAbsent(rs.getString(1), table -> new ArrayList<>()).add(rs.getString(2));
				}
			}
		}
		return hidden;
	}

}
