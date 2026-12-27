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
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 샌드박스 테이블의 행을 복사해 늘린다. 기본 키만 새 번호를 붙이고 나머지 값은 그대로 반복하므로,
 * 값의 분포는 유지되고 같은 값을 가진 행이 그만큼 많아진다.
 */
@Component
public class RowMultiplier {

	private static final Set<String> COPYABLE_KEYS = Set.of("int", "bigint");

	private static final int WRITE_ROWS = 1000;

	private static final int WRITE_SAMPLES = 5;

	/** @return 늘렸으면 참. 기본 키가 정수 하나가 아니거나 다른 유니크 인덱스가 있으면 늘릴 수 없다. */
	public boolean multiply(TeamDatabase database, String schema, String table, int factor) throws SQLException {
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			CopyPlan plan = plan(connection, schema, table);
			if (plan == null) {
				return false;
			}
			for (int copy = 1; copy < factor; copy++) {
				statement.execute(plan.insert(plan.maxKey() * copy, "WHERE " + plan.key() + " <= " + plan.maxKey()));
			}
			if (isPostgres(connection)) {
				PostgresSandbox.analyze(database.sandbox(), schema, List.of(table));
			}
			else {
				statement.execute("ANALYZE TABLE " + plan.table());
			}
			return true;
		}
	}

	/** 1,000행을 넣는 시간의 중앙값(커밋 제외). 넣은 행은 되돌린다. 잴 수 없는 테이블이면 null */
	public Double insertMs(TeamDatabase database, String schema, String table) throws SQLException {
		if (database.sandbox().engine() == Engine.SQLSERVER) {
			return SqlServerSandbox.insertMs(database, schema, table);
		}
		if (database.sandbox().engine() == Engine.ORACLE) {
			return OracleSandbox.insertMs(database, table);
		}
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			CopyPlan plan = plan(connection, schema, table);
			if (plan == null) {
				return null;
			}
			String insert = plan.insert(plan.maxKey(), "ORDER BY " + plan.key() + " LIMIT " + WRITE_ROWS);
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
			finally {
				connection.rollback();
				connection.setAutoCommit(true);
			}
		}
	}

	private record CopyPlan(String table, String key, long maxKey, List<String> columns) {

		String insert(long offset, String filter) {
			String selected = columns.stream()
				.map(column -> column.equals(key) ? key + " + " + offset : column)
				.collect(Collectors.joining(", "));
			return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") SELECT " + selected + " FROM " + table
					+ " " + filter;
		}

	}

	private static boolean isPostgres(Connection connection) throws SQLException {
		return Engine.of(connection) == Engine.POSTGRES;
	}

	/** 복사할 수 없는 테이블이면 null */
	private CopyPlan plan(Connection connection, String schema, String table) throws SQLException {
		String uniqueColumns = "SELECT s.INDEX_NAME, s.COLUMN_NAME, c.DATA_TYPE FROM information_schema.STATISTICS s "
				+ "LEFT JOIN information_schema.COLUMNS c ON c.TABLE_SCHEMA = s.TABLE_SCHEMA "
				+ "AND c.TABLE_NAME = s.TABLE_NAME AND c.COLUMN_NAME = s.COLUMN_NAME "
				+ "WHERE s.TABLE_SCHEMA = ? AND s.TABLE_NAME = ? AND s.NON_UNIQUE = 0";
		boolean postgres = isPostgres(connection);
		String key;
		try (PreparedStatement statement = prepare(connection, postgres ? PostgresSandbox.UNIQUE_COLUMNS : uniqueColumns, schema, table);
				ResultSet rs = statement.executeQuery()) {
			if (!rs.next() || !rs.getString(1).equals("PRIMARY") || !COPYABLE_KEYS.contains(rs.getString(3))) {
				return null;
			}
			key = postgres ? PostgresSandbox.quote(rs.getString(2)) : SandboxSchema.quote(rs.getString(2));
			if (rs.next()) {
				return null;
			}
		}
		String name = postgres ? PostgresSandbox.quote(schema) + "." + PostgresSandbox.quote(table)
				: SandboxSchema.quote(schema) + "." + SandboxSchema.quote(table);
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COALESCE(MAX(" + key + "), 0) FROM " + name)) {
			rs.next();
			return new CopyPlan(name, key, rs.getLong(1), postgres
					? PostgresSandbox.storedColumns(connection, schema, table) : storedColumns(connection, schema, table));
		}
	}

	/** 생성 컬럼에는 값을 넣을 수 없어 뺀다. */
	static List<String> storedColumns(Connection connection, String schema, String table) throws SQLException {
		String sql = "SELECT COLUMN_NAME FROM information_schema.COLUMNS "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COALESCE(GENERATION_EXPRESSION, '') = '' ORDER BY ORDINAL_POSITION";
		List<String> columns = new ArrayList<>();
		try (PreparedStatement statement = prepare(connection, sql, schema, table);
				ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				columns.add(SandboxSchema.quote(rs.getString(1)));
			}
		}
		return columns;
	}

	private static PreparedStatement prepare(Connection connection, String sql, String schema, String table)
			throws SQLException {
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setString(1, schema);
		statement.setString(2, table);
		return statement;
	}

}
