package com.querysentinel.measure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Oracle의 딕셔너리 뷰에서 테이블, 컬럼, 인덱스를 읽는다. 이름은 도구 안 표기대로 소문자로 돌려준다. */
final class OracleSchema {

	private OracleSchema() {
	}

	/** 샌드박스는 접속한 샌드박스 계정 자신의 스키마다. */
	static String owner(Connection connection, String schema) throws SQLException {
		return (schema.startsWith("sandbox_") ? connection.getMetaData().getUserName() : schema).toUpperCase(Locale.ROOT);
	}

	static Map<String, TableInfo> read(Connection connection, String schema, Collection<String> tables) throws SQLException {
		String owner = owner(connection, schema);
		Map<String, TableInfo> result = new LinkedHashMap<>();
		for (String asked : tables) {
			long rows;
			try (PreparedStatement statement = prepare(connection,
					"SELECT NVL(num_rows, 0) FROM all_tables WHERE owner = ? AND table_name = UPPER(?)", owner, asked);
					ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					continue;
				}
				rows = rs.getLong(1);
			}
			Map<String, String> columns = new LinkedHashMap<>();
			try (PreparedStatement statement = prepare(connection,
					"SELECT column_name, data_type FROM all_tab_columns WHERE owner = ? AND table_name = UPPER(?) ORDER BY column_id",
					owner, asked); ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					columns.put(lower(rs.getString(1)), lower(rs.getString(2)));
				}
			}
			Map<String, IndexInfo> indexes = new LinkedHashMap<>();
			// DESC 인덱스와 함수 기반 인덱스의 컬럼은 all_ind_expressions에 식으로 적혀 있다
			try (PreparedStatement statement = prepare(connection, "SELECT CASE WHEN p.index_name IS NULL THEN i.index_name ELSE 'PRIMARY' END, "
					+ "i.uniqueness, c.column_name, c.descend, e.column_expression FROM all_indexes i "
					+ "JOIN all_ind_columns c ON c.index_owner = i.owner AND c.index_name = i.index_name "
					+ "LEFT JOIN all_ind_expressions e ON e.index_owner = c.index_owner AND e.index_name = c.index_name "
					+ "AND e.column_position = c.column_position "
					+ "LEFT JOIN all_constraints p ON p.owner = i.table_owner AND p.index_name = i.index_name AND p.constraint_type = 'P' "
					+ "WHERE i.table_owner = ? AND i.table_name = UPPER(?) AND i.index_type IN ('NORMAL', 'FUNCTION-BASED NORMAL') "
					+ "AND i.visibility = 'VISIBLE' ORDER BY i.index_name, c.column_position", owner, asked);
					ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String name = rs.getString(1).equals("PRIMARY") ? "PRIMARY" : lower(rs.getString(1));
					boolean unique = rs.getString(2).equals("UNIQUE");
					String column = lower(rs.getString(3));
					String descend = rs.getString(4);
					// LONG 컬럼은 마지막에 읽는다
					String expression = rs.getString(5);
					if (expression != null) {
						column = expression.matches("\"[^\"]+\"") ? lower(expression.substring(1, expression.length() - 1))
								: "(" + lower(expression) + ")";
					}
					indexes.computeIfAbsent(name, key -> new IndexInfo(asked, key, unique, new ArrayList<>()))
						.columns()
						.add(descend.equals("DESC") ? column + " DESC" : column);
				}
			}
			result.put(asked, new TableInfo(asked, rows, columns, List.copyOf(indexes.values()), new HashMap<>(), false, Set.of()));
		}
		return result;
	}

	static List<String> tableNames(Connection connection, String schema) throws SQLException {
		List<String> names = new ArrayList<>();
		// 대문자가 아닌 이름은 지원하지 않는다
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT table_name FROM all_tables WHERE owner = ? AND table_name = UPPER(table_name) ORDER BY table_name")) {
			statement.setString(1, owner(connection, schema));
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(lower(rs.getString(1)));
				}
			}
		}
		return names;
	}

	private static String lower(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private static PreparedStatement prepare(Connection connection, String sql, String owner, String table) throws SQLException {
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setString(1, owner);
		statement.setString(2, table);
		return statement;
	}

}
