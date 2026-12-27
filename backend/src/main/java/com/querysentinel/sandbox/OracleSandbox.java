package com.querysentinel.sandbox;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.team.TeamDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Oracle의 샌드박스. 스키마(사용자)를 만들려면 큰 권한이 필요하므로 샌드박스 계정 자신의 스키마에 복제한다.
 * 주석으로 표시한 복제본만 지우고, 다른 테이블이 있는 계정은 쓰지 않는다. 서버마다 한 번에 한 작업만 돈다.
 */
public final class OracleSandbox {

	private static final Logger log = LoggerFactory.getLogger(OracleSandbox.class);

	private static final String MARK = "querysentinel sandbox";

	private static final int WRITE_ROWS = 1000;

	private static final int WRITE_SAMPLES = 5;

	private static final String OURS = "SELECT table_name FROM user_tab_comments WHERE comments = '" + MARK + "'";

	private OracleSandbox() {
	}

	/** 접속할 때, 샌드박스 계정이 검사할 스키마가 아니고 비어 있으며 테이블을 만들 수 있는지 본다. */
	public static void verify(SqlDatabase sandbox, String schema) {
		try (Connection connection = open(sandbox); Statement statement = connection.createStatement()) {
			if (connection.getMetaData().getUserName().equalsIgnoreCase(schema)) {
				throw ApiException.badRequest("Oracle의 샌드박스 계정은 검사할 스키마의 계정과 달라야 합니다.");
			}
			List<String> others = names(statement,
					"SELECT table_name FROM user_tables WHERE table_name NOT IN (" + OURS + ") AND ROWNUM <= 5");
			if (!others.isEmpty()) {
				throw ApiException.badRequest("샌드박스 계정에는 다른 테이블이 없어야 합니다: " + String.join(", ", others));
			}
			dropTables(statement);
			createMarked(statement, "QS_PROBE", "(x NUMBER)");
			statement.execute("DROP TABLE \"QS_PROBE\" PURGE");
		}
		catch (SQLException e) {
			throw ApiException.badRequest("샌드박스 계정이 자기 스키마에 테이블을 만들 수 없습니다: " + e.getMessage());
		}
	}

	static void create(TeamDatabase database, Collection<String> tables, long maxCloneRows) throws SQLException {
		String schema = database.schema().toUpperCase(java.util.Locale.ROOT);
		try (Connection connection = open(database.sandbox()); Statement statement = connection.createStatement()) {
			dropTables(statement);
			for (String table : tables) {
				requireCloneable(connection, schema, table, maxCloneRows);
			}
			for (String table : tables) {
				String copy = quote(table);
				String source = quote(schema) + "." + copy;
				createMarked(statement, table, "AS SELECT * FROM " + source + " WHERE 1 = 0");
				statement.execute("INSERT /*+ APPEND */ INTO " + copy + " SELECT * FROM " + source);
				for (String ddl : indexDdl(connection, schema, table)) {
					statement.execute(ddl);
				}
			}
			analyze(connection, tables);
		}
	}

	static void applyDdl(TeamDatabase database, String ddl, Collection<String> tables) throws SQLException {
		try (Connection connection = open(database.sandbox()); Statement statement = connection.createStatement()) {
			for (String each : Engine.ORACLE.ddl(ddl)) {
				statement.execute(each);
			}
			analyze(connection, tables);
		}
	}

	/** 기본 키를 뺀 인덱스의 크기 합 */
	static long indexBytes(TeamDatabase database) throws SQLException {
		try (Connection connection = open(database.sandbox()); Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT NVL(SUM(bytes), 0) FROM user_segments WHERE segment_name IN "
						+ "(SELECT index_name FROM user_indexes WHERE table_name IN (" + OURS + ")) AND segment_name NOT IN "
						+ "(SELECT index_name FROM user_constraints WHERE constraint_type = 'P')")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	static void drop(TeamDatabase database) {
		try (Connection connection = open(database.sandbox()); Statement statement = connection.createStatement()) {
			dropTables(statement);
		}
		catch (SQLException | RuntimeException e) {
			log.error("샌드박스 테이블을 지우지 못했습니다. 나중에 다시 지웁니다.", e);
		}
	}

	/** 있는 행을 다시 넣어 보고 되돌린다. 숫자 기본 키는 겹치지 않게 최댓값을 더한다. 그래도 넣지 못하면 null */
	static Double insertMs(TeamDatabase database, String table) throws SQLException {
		try (Connection connection = open(database.sandbox()); Statement statement = connection.createStatement()) {
			List<String> columns = new ArrayList<>();
			List<String> values = new ArrayList<>();
			try (PreparedStatement query = connection.prepareStatement("SELECT c.column_name, CASE WHEN c.data_type = 'NUMBER' AND EXISTS "
					+ "(SELECT 1 FROM user_constraints k JOIN user_cons_columns kc ON kc.constraint_name = k.constraint_name "
					+ "WHERE k.constraint_type = 'P' AND k.table_name = c.table_name AND kc.column_name = c.column_name) THEN 1 ELSE 0 END "
					+ "FROM user_tab_columns c WHERE c.table_name = UPPER(?) ORDER BY c.column_id")) {
				query.setString(1, table);
				try (ResultSet rs = query.executeQuery()) {
					while (rs.next()) {
						String column = quote(rs.getString(1));
						columns.add(column);
						values.add(rs.getInt(2) == 1
								? column + " + (SELECT MAX(" + column + ") FROM " + quote(table) + ")" : column);
					}
				}
			}
			String insert = "INSERT INTO " + quote(table) + " (" + String.join(", ", columns) + ") SELECT " + String.join(", ", values)
					+ " FROM " + quote(table) + " WHERE ROWNUM <= " + WRITE_ROWS;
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

	private static Connection open(SqlDatabase sandbox) throws SQLException {
		return sandbox.open("sandbox_0");
	}

	/** 도구 안의 이름은 소문자다. */
	private static String quote(String name) {
		return "\"" + name.toUpperCase(java.util.Locale.ROOT).replace("\"", "") + "\"";
	}

	private static void createMarked(Statement statement, String table, String definition) throws SQLException {
		statement.execute("CREATE TABLE " + quote(table) + " " + definition);
		statement.execute("COMMENT ON TABLE " + quote(table) + " IS '" + MARK + "'");
	}

	private static void dropTables(Statement statement) throws SQLException {
		for (String table : names(statement, OURS)) {
			statement.execute("DROP TABLE " + quote(table) + " PURGE");
		}
	}

	private static List<String> names(Statement statement, String sql) throws SQLException {
		List<String> names = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				names.add(rs.getString(1));
			}
		}
		return names;
	}

	private static void analyze(Connection connection, Collection<String> tables) throws SQLException {
		try (PreparedStatement statement = connection
			.prepareStatement("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, UPPER(?), cascade => TRUE); END;")) {
			for (String table : tables) {
				statement.setString(1, table);
				statement.execute();
			}
		}
	}

	/** 통계는 오래됐을 수 있어 상한보다 하나 더까지만 세어 본다. */
	private static void requireCloneable(Connection connection, String schema, String table, long maxCloneRows) throws SQLException {
		try (PreparedStatement statement = connection
			.prepareStatement("SELECT 1 FROM all_tables WHERE owner = ? AND table_name = UPPER(?)")) {
			statement.setString(1, schema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new SandboxSkippedException("뷰이거나 없는 테이블이라 복제할 수 없습니다: " + table);
				}
			}
		}
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(
				"SELECT COUNT(*) FROM (SELECT 1 FROM " + quote(schema) + "." + quote(table) + " WHERE ROWNUM <= " + (maxCloneRows + 1) + ")")) {
			rs.next();
			if (rs.getLong(1) > maxCloneRows) {
				throw new SandboxSkippedException(String.format("%s 테이블이 복제 상한 %,d행을 넘습니다.", table, maxCloneRows));
			}
		}
	}

	private record Index(boolean unique, boolean primary, List<String> columns) {
	}

	private static List<String> indexDdl(Connection connection, String schema, String table) throws SQLException {
		Map<String, Index> indexes = new LinkedHashMap<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT i.index_name, i.uniqueness, p.index_name, c.column_name, "
				+ "c.descend, e.column_expression FROM all_indexes i "
				+ "JOIN all_ind_columns c ON c.index_owner = i.owner AND c.index_name = i.index_name "
				+ "LEFT JOIN all_ind_expressions e ON e.index_owner = c.index_owner AND e.index_name = c.index_name "
				+ "AND e.column_position = c.column_position "
				+ "LEFT JOIN all_constraints p ON p.owner = i.table_owner AND p.index_name = i.index_name AND p.constraint_type = 'P' "
				+ "WHERE i.table_owner = ? AND i.table_name = UPPER(?) AND i.index_type IN ('NORMAL', 'FUNCTION-BASED NORMAL') "
				+ "ORDER BY i.index_name, c.column_position")) {
			statement.setString(1, schema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String name = rs.getString(1);
					boolean unique = rs.getString(2).equals("UNIQUE");
					boolean primary = rs.getString(3) != null;
					String column = quote(rs.getString(4));
					boolean descending = rs.getString(5).equals("DESC");
					// LONG 컬럼은 마지막에 읽는다
					String expression = rs.getString(6);
					indexes.computeIfAbsent(name, key -> new Index(unique, primary, new ArrayList<>()))
						.columns()
						.add((expression == null ? column : expression) + (descending ? " DESC" : ""));
				}
			}
		}
		return indexes.entrySet().stream().map(entry -> {
			Index index = entry.getValue();
			String columns = " (" + String.join(", ", index.columns()) + ")";
			return index.primary()
					? "ALTER TABLE " + quote(table) + " ADD CONSTRAINT " + quote(entry.getKey()) + " PRIMARY KEY" + columns
					: "CREATE " + (index.unique() ? "UNIQUE " : "") + "INDEX " + quote(entry.getKey()) + " ON " + quote(table) + columns;
		}).toList();
	}

}
