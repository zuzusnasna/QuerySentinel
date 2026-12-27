package com.querysentinel.sandbox;

import com.querysentinel.common.Engine;
import com.querysentinel.team.TeamDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * SQL Server의 샌드박스. 스키마를 앞에 붙이지 않은 이름이 복제본을 가리키도록, 스키마가 아니라 sandbox_* 데이터베이스를 만들고
 * 그 안의 dbo에 테이블을 복제한다.
 */
final class SqlServerSandbox {

	private static final int WRITE_ROWS = 1000;

	private static final int WRITE_SAMPLES = 5;

	private static final String INDEXES = """
			SELECT CASE WHEN i.is_primary_key = 1
			    THEN 'ALTER TABLE ' + QUOTENAME(?) + ' ADD CONSTRAINT ' + QUOTENAME(i.name) + ' PRIMARY KEY ' + i.type_desc COLLATE database_default
			    ELSE 'CREATE ' + CASE WHEN i.is_unique = 1 THEN 'UNIQUE ' ELSE '' END + i.type_desc COLLATE database_default
			      + ' INDEX ' + QUOTENAME(i.name) + ' ON ' + QUOTENAME(?) END
			  + ' (' + (SELECT STRING_AGG(QUOTENAME(c.name) + CASE WHEN ic.is_descending_key = 1 THEN ' DESC' ELSE '' END, ', ')
			      WITHIN GROUP (ORDER BY ic.key_ordinal) FROM sys.index_columns ic
			      JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
			      WHERE ic.object_id = i.object_id AND ic.index_id = i.index_id AND ic.is_included_column = 0) + ')'
			  + COALESCE(' INCLUDE (' + (SELECT STRING_AGG(QUOTENAME(c.name), ', ') FROM sys.index_columns ic
			      JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
			      WHERE ic.object_id = i.object_id AND ic.index_id = i.index_id AND ic.is_included_column = 1) + ')', '')
			  + COALESCE(' WHERE ' + i.filter_definition, '')
			FROM sys.indexes i
			WHERE i.object_id = OBJECT_ID(QUOTENAME(?) + '.' + QUOTENAME(?), 'U') AND i.type IN (1, 2) AND i.is_disabled = 0
			  AND i.is_hypothetical = 0
			ORDER BY i.type, i.index_id""";

	private SqlServerSandbox() {
	}

	static void create(TeamDatabase database, String sandbox, Collection<String> tables, long maxCloneRows) throws SQLException {
		try (Connection connection = database.sandbox().open(database.schema()); Statement statement = connection.createStatement()) {
			String source = quote(connection.getCatalog());
			String collation;
			try (ResultSet rs = statement.executeQuery("SELECT CONVERT(nvarchar(128), DATABASEPROPERTYEX(DB_NAME(), 'Collation'))")) {
				rs.next();
				collation = rs.getString(1);
			}
			List<List<String>> indexes = new ArrayList<>();
			for (String table : tables) {
				requireCloneable(connection, database.schema(), table, maxCloneRows);
				indexes.add(indexDdl(connection, database.schema(), table));
			}
			statement.execute("DROP DATABASE IF EXISTS " + quote(sandbox));
			statement.execute("CREATE DATABASE " + quote(sandbox) + " COLLATE " + collation);
			for (String table : tables) {
				statement.execute("SELECT * INTO " + quote(sandbox) + ".dbo." + quote(table) + " FROM " + source + "."
						+ quote(database.schema()) + "." + quote(table));
			}
			connection.setCatalog(sandbox);
			for (List<String> each : indexes) {
				for (String ddl : each) {
					statement.execute(ddl);
				}
			}
		}
	}

	static void applyDdl(TeamDatabase database, String sandbox, String ddl) throws SQLException {
		try (Connection connection = database.sandbox().open(sandbox); Statement statement = connection.createStatement()) {
			for (String each : Engine.SQLSERVER.ddl(ddl)) {
				statement.execute(each);
			}
		}
	}

	/** 보조 인덱스의 크기 합 */
	static long indexBytes(TeamDatabase database, String sandbox) throws SQLException {
		try (Connection connection = database.sandbox().open(sandbox); Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COALESCE(SUM(s.used_page_count), 0) * 8192 "
						+ "FROM sys.dm_db_partition_stats s JOIN sys.tables t ON t.object_id = s.object_id WHERE s.index_id > 1")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	/** 있는 행을 다시 넣어 보고 되돌린다. 유니크 값이 겹치는 테이블이면 재지 않고 null */
	static Double insertMs(TeamDatabase database, String sandbox, String table) throws SQLException {
		try (Connection connection = database.sandbox().open(sandbox); Statement statement = connection.createStatement()) {
			List<String> columns = new ArrayList<>();
			try (PreparedStatement query = connection.prepareStatement("SELECT name FROM sys.columns WHERE object_id = OBJECT_ID(?, 'U') "
					+ "AND is_identity = 0 AND is_computed = 0 AND TYPE_NAME(system_type_id) <> 'timestamp' ORDER BY column_id")) {
				query.setString(1, "dbo." + quote(table));
				try (ResultSet rs = query.executeQuery()) {
					while (rs.next()) {
						columns.add(quote(rs.getString(1)));
					}
				}
			}
			String list = String.join(", ", columns);
			String insert = "INSERT INTO " + quote(table) + " (" + list + ") SELECT TOP " + WRITE_ROWS + " " + list + " FROM " + quote(table);
			connection.setAutoCommit(false);
			try {
				double[] times = new double[WRITE_SAMPLES];
				for (int i = -1; i < WRITE_SAMPLES; i++) {
					long started = System.nanoTime();
					statement.execute(insert);
					if (i >= 0) {
						times[i] = (System.nanoTime() - started) / 1e6;
					}
					connection.rollback();
				}
				Arrays.sort(times);
				return times[WRITE_SAMPLES / 2];
			}
			catch (SQLException e) {
				return null;
			}
			finally {
				connection.rollback();
				connection.setAutoCommit(true);
			}
		}
	}

	static String quote(String name) {
		return "[" + name.replace("]", "]]") + "]";
	}

	private static List<String> indexDdl(Connection connection, String schema, String table) throws SQLException {
		List<String> ddl = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(INDEXES)) {
			statement.setString(1, table);
			statement.setString(2, table);
			statement.setString(3, schema);
			statement.setString(4, table);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					ddl.add(rs.getString(1));
				}
			}
		}
		return ddl;
	}

	private static void requireCloneable(Connection connection, String schema, String table, long maxCloneRows) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT SUM(rows) FROM sys.partitions WHERE index_id IN (0, 1) AND object_id = OBJECT_ID(QUOTENAME(?) + '.' + QUOTENAME(?), 'U')")) {
			statement.setString(1, schema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				long rows = rs.getLong(1);
				if (rs.wasNull()) {
					throw new SandboxSkippedException("뷰이거나 없는 테이블이라 복제할 수 없습니다: " + table);
				}
				if (rows > maxCloneRows) {
					throw new SandboxSkippedException(
							String.format("%s 테이블이 약 %,d행으로 복제 상한 %,d행을 넘습니다.", table, rows, maxCloneRows));
				}
			}
		}
	}

}
