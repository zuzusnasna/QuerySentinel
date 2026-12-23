package com.querysentinel.sandbox;

import com.querysentinel.common.SqlDatabase;
import com.querysentinel.team.TeamDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** PostgreSQL의 임시 스키마. 다른 데이터베이스의 테이블은 읽을 수 없어, 대상과 같은 데이터베이스 안에 만든다. */
final class PostgresSandbox {

	private record Index(String name, String definition, boolean primary) {
	}

	private PostgresSandbox() {
	}

	static void create(TeamDatabase database, String schema, Collection<String> tables, long maxCloneRows) throws SQLException {
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			for (String table : tables) {
				requireCloneable(connection, database.schema(), table, maxCloneRows);
			}
			statement.execute("DROP SCHEMA IF EXISTS " + quote(schema) + " CASCADE");
			statement.execute("CREATE SCHEMA " + quote(schema));
			for (String table : tables) {
				String source = quote(database.schema()) + "." + quote(table);
				String copy = quote(schema) + "." + quote(table);
				String columns = String.join(", ", storedColumns(connection, database.schema(), table));
				// 기본값과 IDENTITY는 원본의 시퀀스를 건드릴 수 있어 가져오지 않는다
				statement.execute("CREATE TABLE " + copy + " (LIKE " + source
						+ " INCLUDING ALL EXCLUDING INDEXES EXCLUDING DEFAULTS EXCLUDING IDENTITY)");
				statement.execute("INSERT INTO " + copy + " (" + columns + ") SELECT " + columns + " FROM " + source);
				copyIndexes(connection, statement, database.schema(), table, copy);
			}
		}
		analyze(database.sandbox(), schema, tables);
	}

	/** LIKE로 복사하면 인덱스 이름이 바뀌므로 원본의 정의로 다시 만든다. */
	private static void copyIndexes(Connection connection, Statement statement, String schema, String table, String copy)
			throws SQLException {
		String sql = "SELECT x.relname, pg_get_indexdef(i.indexrelid), i.indisprimary, "
				+ "' ON ' || quote_ident(n.nspname) || '.' || quote_ident(t.relname) || ' USING ' "
				+ "FROM pg_index i JOIN pg_class x ON x.oid = i.indexrelid "
				+ "JOIN pg_class t ON t.oid = i.indrelid JOIN pg_namespace n ON n.oid = t.relnamespace "
				+ "WHERE n.nspname = ? AND t.relname = ? AND i.indisvalid ORDER BY x.relname";
		List<Index> indexes = new ArrayList<>();
		try (PreparedStatement select = prepare(connection, sql, schema, table); ResultSet rs = select.executeQuery()) {
			while (rs.next()) {
				indexes.add(new Index(rs.getString(1), rs.getString(2).replace(rs.getString(4), " ON " + copy + " USING "),
						rs.getBoolean(3)));
			}
		}
		for (Index index : indexes) {
			if (!index.definition().contains(" ON " + copy + " ")) {
				throw new SandboxSkippedException("복제할 수 없는 인덱스입니다: " + index.name());
			}
			statement.execute(index.definition());
			if (index.primary()) {
				statement.execute("ALTER TABLE " + copy + " ADD CONSTRAINT " + quote(index.name()) + " PRIMARY KEY USING INDEX "
						+ quote(index.name()));
			}
		}
	}

	static void applyDdl(SqlDatabase sandbox, String schema, List<String> ddl, Collection<String> tables) throws SQLException {
		try (Connection connection = sandbox.open(schema); Statement statement = connection.createStatement()) {
			for (String each : ddl) {
				statement.execute(each);
			}
		}
		analyze(sandbox, schema, tables);
	}

	/** 통계와 함께 visibility map도 채워야 인덱스만 읽는 계획을 제대로 잴 수 있다. */
	static void analyze(SqlDatabase sandbox, String schema, Collection<String> tables) throws SQLException {
		try (Connection connection = sandbox.open(); Statement statement = connection.createStatement()) {
			for (String table : tables) {
				statement.execute("VACUUM (ANALYZE) " + quote(schema) + "." + quote(table));
			}
		}
	}

	static long indexBytes(SqlDatabase sandbox, String schema) throws SQLException {
		try (Connection connection = sandbox.open();
				PreparedStatement statement = connection.prepareStatement("SELECT coalesce(sum(pg_indexes_size(t.oid)), 0) "
						+ "FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace WHERE n.nspname = ? AND t.relkind = 'r'")) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				return rs.getLong(1);
			}
		}
	}

	private static void requireCloneable(Connection connection, String schema, String table, long maxCloneRows) throws SQLException {
		String sql = "SELECT t.relkind::text, greatest(t.reltuples, pg_stat_get_live_tuples(t.oid))::bigint "
				+ "FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace WHERE n.nspname = ? AND t.relname = ?";
		try (PreparedStatement statement = prepare(connection, sql, schema, table); ResultSet rs = statement.executeQuery()) {
			if (!rs.next() || !rs.getString(1).equals("r")) {
				throw new SandboxSkippedException("뷰나 파티션 테이블이거나 없는 테이블이라 복제할 수 없습니다: " + table);
			}
			if (rs.getLong(2) > maxCloneRows) {
				throw new SandboxSkippedException(
						String.format("%s 테이블이 약 %,d행으로 복제 상한 %,d행을 넘습니다.", table, rs.getLong(2), maxCloneRows));
			}
		}
	}

	/** 유니크 인덱스의 컬럼. 기본 키가 먼저 나온다. */
	static final String UNIQUE_COLUMNS = "SELECT CASE WHEN i.indisprimary THEN 'PRIMARY' ELSE 'UNIQUE' END, a.attname, "
			+ "CASE a.atttypid::regtype::text WHEN 'integer' THEN 'int' ELSE a.atttypid::regtype::text END "
			+ "FROM pg_index i JOIN pg_class t ON t.oid = i.indrelid JOIN pg_namespace n ON n.oid = t.relnamespace "
			+ "CROSS JOIN LATERAL unnest(i.indkey) k(num) LEFT JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.num "
			+ "WHERE n.nspname = ? AND t.relname = ? AND i.indisunique ORDER BY i.indisprimary DESC";

	/** 생성 컬럼에는 값을 넣을 수 없어 뺀다. */
	static List<String> storedColumns(Connection connection, String schema, String table) throws SQLException {
		String sql = "SELECT a.attname FROM pg_attribute a JOIN pg_class t ON t.oid = a.attrelid "
				+ "JOIN pg_namespace n ON n.oid = t.relnamespace WHERE n.nspname = ? AND t.relname = ? "
				+ "AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = '' ORDER BY a.attnum";
		List<String> columns = new ArrayList<>();
		try (PreparedStatement statement = prepare(connection, sql, schema, table); ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				columns.add(quote(rs.getString(1)));
			}
		}
		return columns;
	}

	private static PreparedStatement prepare(Connection connection, String sql, String schema, String table) throws SQLException {
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setString(1, schema);
		statement.setString(2, table);
		return statement;
	}

	static String quote(String identifier) {
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}

}
