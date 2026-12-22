package com.querysentinel.measure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** information_schema에서 테이블, 컬럼, 인덱스를 읽는다. 뷰나 없는 테이블은 결과에서 빠진다. */
@Component
public class SchemaReader {

	public Map<String, TableInfo> read(Connection connection, String schema, Collection<String> tables)
			throws SQLException {
		Map<String, TableInfo> result = new LinkedHashMap<>();
		for (String table : tables) {
			Long rows = estimatedRows(connection, schema, table);
			if (rows != null) {
				result.put(table, new TableInfo(table, rows, columns(connection, schema, table),
						indexes(connection, schema, table)));
			}
		}
		return result;
	}

	public List<String> tableNames(Connection connection, String schema) throws SQLException {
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
		String sql = "SELECT DISTINCT TABLE_NAME, INDEX_NAME FROM information_schema.STATISTICS "
				+ "WHERE TABLE_SCHEMA = ? AND IS_VISIBLE = 'NO' ORDER BY TABLE_NAME, INDEX_NAME";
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

	private Long estimatedRows(Connection connection, String schema, String table) throws SQLException {
		String sql = "SELECT TABLE_ROWS FROM information_schema.TABLES "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND TABLE_TYPE = 'BASE TABLE'";
		try (PreparedStatement statement = prepare(connection, sql, schema, table);
				ResultSet rs = statement.executeQuery()) {
			return rs.next() ? rs.getLong(1) : null;
		}
	}

	private Map<String, String> columns(Connection connection, String schema, String table) throws SQLException {
		String sql = "SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION";
		Map<String, String> columns = new LinkedHashMap<>();
		try (PreparedStatement statement = prepare(connection, sql, schema, table);
				ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				columns.put(rs.getString(1).toLowerCase(Locale.ROOT), rs.getString(2).toLowerCase(Locale.ROOT));
			}
		}
		return columns;
	}

	private List<IndexInfo> indexes(Connection connection, String schema, String table) throws SQLException {
		// 함수 인덱스는 COLUMN_NAME이 NULL이고, 앞부분 인덱스(SUB_PART)는 전체 컬럼 인덱스와 같지 않다
		String sql = "SELECT INDEX_NAME, NON_UNIQUE, COLUMN_NAME, SUB_PART, COLLATION FROM information_schema.STATISTICS "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND INDEX_TYPE = 'BTREE' AND IS_VISIBLE = 'YES' "
				+ "ORDER BY INDEX_NAME, SEQ_IN_INDEX";
		Map<String, IndexInfo> indexes = new LinkedHashMap<>();
		try (PreparedStatement statement = prepare(connection, sql, schema, table);
				ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				String column = rs.getString(3);
				String label = column == null ? "(expression)" : column.toLowerCase(Locale.ROOT);
				if (rs.getObject(4) != null) {
					label += "(" + rs.getInt(4) + ")";
				}
				if ("D".equals(rs.getString(5))) {
					label += " DESC";
				}
				String name = rs.getString(1);
				boolean unique = rs.getInt(2) == 0;
				indexes.computeIfAbsent(name, key -> new IndexInfo(table, key, unique, new ArrayList<>()))
					.columns()
					.add(label);
			}
		}
		return List.copyOf(indexes.values());
	}

	private PreparedStatement prepare(Connection connection, String sql, String schema, String table)
			throws SQLException {
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setString(1, schema);
		statement.setString(2, table);
		return statement;
	}

}
