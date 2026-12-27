package com.querysentinel.measure;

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

/** SQL Server의 시스템 뷰에서 테이블, 컬럼, 인덱스를 읽는다. */
final class SqlServerSchema {

	private SqlServerSchema() {
	}

	/** 샌드박스는 sandbox_* 데이터베이스이고 그 안의 테이블은 dbo에 있다. */
	private static String namespace(String schema) {
		return schema.startsWith("sandbox_") ? "dbo" : schema;
	}

	static Map<String, TableInfo> read(Connection connection, String schema, Collection<String> tables) throws SQLException {
		Map<String, TableInfo> result = new LinkedHashMap<>();
		for (String asked : tables) {
			String table = "QUOTENAME(?) + '.' + QUOTENAME(?)";
			Long rows = null;
			try (PreparedStatement statement = prepare(connection, "SELECT SUM(p.rows) FROM sys.partitions p "
					+ "WHERE p.index_id IN (0, 1) AND p.object_id = OBJECT_ID(" + table + ", 'U')", schema, asked);
					ResultSet rs = statement.executeQuery()) {
				rs.next();
				long found = rs.getLong(1);
				rows = rs.wasNull() ? null : found;
			}
			if (rows == null) {
				continue;
			}
			Map<String, String> columns = new LinkedHashMap<>();
			Map<String, String> generated = new HashMap<>();
			Set<String> ignoringCase = new HashSet<>();
			try (PreparedStatement statement = prepare(connection, "SELECT c.name, TYPE_NAME(c.user_type_id), cc.definition, c.collation_name "
					+ "FROM sys.columns c LEFT JOIN sys.computed_columns cc ON cc.object_id = c.object_id AND cc.column_id = c.column_id "
					+ "WHERE c.object_id = OBJECT_ID(" + table + ", 'U') ORDER BY c.column_id", schema, asked);
					ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String column = rs.getString(1).toLowerCase(Locale.ROOT);
					columns.put(column, rs.getString(2).toLowerCase(Locale.ROOT));
					if (rs.getString(3) != null) {
						generated.put(column, rs.getString(3));
					}
					if (rs.getString(4) != null && rs.getString(4).contains("_CI")) {
						ignoringCase.add(column);
					}
				}
			}
			Map<String, IndexInfo> indexes = new LinkedHashMap<>();
			// shortcut: 필터 인덱스는 보지 않는다. 조건까지 따지려면 PartialIndexes에 T-SQL 식을 더해야 한다
			try (PreparedStatement statement = prepare(connection, "SELECT CASE WHEN i.is_primary_key = 1 THEN 'PRIMARY' ELSE i.name END, "
					+ "i.is_unique, c.name, ic.is_descending_key, ic.is_included_column FROM sys.indexes i "
					+ "JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id "
					+ "JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id "
					+ "WHERE i.type IN (1, 2) AND i.is_disabled = 0 AND i.is_hypothetical = 0 AND i.has_filter = 0 "
					+ "AND i.object_id = OBJECT_ID(" + table + ", 'U') ORDER BY i.index_id, ic.is_included_column, ic.key_ordinal",
					schema, asked);
					ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String name = rs.getString(1);
					boolean unique = rs.getBoolean(2);
					// INCLUDE 컬럼은 검색 키가 아니다. 이름에 표시해 두면, 지울 때 잃는 것이 있는 인덱스를 중복으로 보지 않는다
					String column = rs.getString(3).toLowerCase(Locale.ROOT)
							+ (rs.getBoolean(5) ? " INCLUDE" : rs.getBoolean(4) ? " DESC" : "");
					indexes.computeIfAbsent(name, key -> new IndexInfo(asked, key, unique, new ArrayList<>())).columns().add(column);
				}
			}
			result.put(asked, new TableInfo(asked, rows, columns, List.copyOf(indexes.values()), generated, true, ignoringCase));
		}
		return result;
	}

	static List<String> tableNames(Connection connection, String schema) throws SQLException {
		List<String> names = new ArrayList<>();
		try (PreparedStatement statement = connection
			.prepareStatement("SELECT name FROM sys.tables WHERE schema_id = SCHEMA_ID(?) ORDER BY name")) {
			statement.setString(1, namespace(schema));
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/** 실행 계획에서 PRIMARY로 바꿔 보일 기본 키 인덱스의 이름 */
	static Set<String> primaryNames(Connection connection) throws SQLException {
		Set<String> names = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT name FROM sys.indexes WHERE is_primary_key = 1");
				ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				names.add(rs.getString(1));
			}
		}
		return names;
	}

	private static PreparedStatement prepare(Connection connection, String sql, String schema, String table) throws SQLException {
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setString(1, namespace(schema));
		statement.setString(2, table);
		return statement;
	}

}
