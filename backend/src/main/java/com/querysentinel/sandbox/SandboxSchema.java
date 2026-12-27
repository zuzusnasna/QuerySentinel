package com.querysentinel.sandbox;

import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.team.TeamDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 작업마다 쓰는 임시 스키마(sandbox_이름)를 만들고 지운다. 대상 스키마에서는 읽기만 한다. */
@Component
public class SandboxSchema {

	private static final Logger log = LoggerFactory.getLogger(SandboxSchema.class);

	private static final String PREFIX = "sandbox_";

	private final long maxCloneRows;

	SandboxSchema(QsProperties properties) {
		this.maxCloneRows = properties.sandbox().maxCloneRows();
	}

	/** @param key 스키마 이름 뒤에 붙는 작업 구분자. 검증은 숫자, 실험은 e와 숫자 */
	public String create(TeamDatabase database, String key, Collection<String> tables) throws SQLException {
		String schema = PREFIX + key;
		if (isPostgres(database)) {
			PostgresSandbox.create(database, schema, tables, maxCloneRows);
			return schema;
		}
		if (isSqlServer(database)) {
			SqlServerSandbox.create(database, schema, tables, maxCloneRows);
			return schema;
		}
		if (isOracle(database)) {
			OracleSandbox.create(database, tables, maxCloneRows);
			return schema;
		}
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			for (String table : tables) {
				requireCloneable(connection, database.schema(), table);
			}
			statement.execute("DROP DATABASE IF EXISTS " + quote(schema));
			statement.execute("CREATE DATABASE " + quote(schema));
			for (String table : tables) {
				String source = quote(database.schema()) + "." + quote(table);
				String copy = quote(schema) + "." + quote(table);
				String columns = String.join(", ", RowMultiplier.storedColumns(connection, database.schema(), table));
				statement.execute("CREATE TABLE " + copy + " LIKE " + source);
				statement.execute("INSERT INTO " + copy + " (" + columns + ") SELECT " + columns + " FROM " + source);
			}
			analyze(statement, schema, tables);
		}
		return schema;
	}

	public void applyDdl(TeamDatabase database, String schema, String ddl, Collection<String> tables) throws SQLException {
		if (isPostgres(database)) {
			PostgresSandbox.applyDdl(database.sandbox(), schema, Engine.POSTGRES.ddl(ddl), tables);
			return;
		}
		if (isSqlServer(database)) {
			SqlServerSandbox.applyDdl(database, schema, ddl);
			return;
		}
		if (isOracle(database)) {
			OracleSandbox.applyDdl(database, ddl, tables);
			return;
		}
		try (Connection connection = database.sandbox().open(schema); Statement statement = connection.createStatement()) {
			for (String each : database.sandbox().engine().ddl(ddl)) {
				statement.execute(each);
			}
			analyze(statement, schema, tables);
		}
	}

	/** 테이블들의 보조 인덱스 크기 합. 통계 캐시를 끄고 읽는다. */
	public long indexBytes(TeamDatabase database, String schema) throws SQLException {
		if (isPostgres(database)) {
			return PostgresSandbox.indexBytes(database.sandbox(), schema);
		}
		if (isSqlServer(database)) {
			return SqlServerSandbox.indexBytes(database, schema);
		}
		if (isOracle(database)) {
			return OracleSandbox.indexBytes(database);
		}
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			// MariaDB는 통계를 캐시하지 않고 이 변수도 없다
			if (database.sandbox().engine() == Engine.MYSQL) {
				statement.execute("SET SESSION information_schema_stats_expiry = 0");
			}
			try (ResultSet rs = statement.executeQuery(
					"SELECT SUM(INDEX_LENGTH) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '" + schema + "'")) {
				rs.next();
				return rs.getLong(1);
			}
		}
	}

	void drop(TeamDatabase database, String key) {
		dropSchema(database, PREFIX + key);
	}

	/** 서버가 검증 도중 꺼졌을 때 남은 임시 스키마를 지운다. */
	void dropLeftovers(TeamDatabase database) {
		// Oracle의 샌드박스는 스키마가 아니라 샌드박스 계정에 남은 테이블이다
		if (isOracle(database)) {
			OracleSandbox.drop(database);
			return;
		}
		List<String> leftovers = new ArrayList<>();
		try (Connection connection = database.sandbox().open();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(isPostgres(database)
						? "SELECT nspname FROM pg_namespace WHERE nspname LIKE 'sandbox\\_%'"
						: isSqlServer(database) ? "SELECT name FROM sys.databases WHERE name LIKE 'sandbox[_]%'"
								: "SHOW DATABASES LIKE 'sandbox\\_%'")) {
			while (rs.next()) {
				leftovers.add(rs.getString(1));
			}
		}
		catch (SQLException e) {
			log.warn("남은 샌드박스 스키마를 확인하지 못했습니다.", e);
		}
		leftovers.stream().filter(name -> name.matches(PREFIX + "e?\\d+")).forEach(schema -> dropSchema(database, schema));
	}

	private static boolean isPostgres(TeamDatabase database) {
		return database.sandbox().engine() == Engine.POSTGRES;
	}

	private static boolean isSqlServer(TeamDatabase database) {
		return database.sandbox().engine() == Engine.SQLSERVER;
	}

	private static boolean isOracle(TeamDatabase database) {
		return database.sandbox().engine() == Engine.ORACLE;
	}

	private void dropSchema(TeamDatabase database, String schema) {
		if (isOracle(database)) {
			OracleSandbox.drop(database);
			return;
		}
		try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
			statement.execute(isPostgres(database) ? "DROP SCHEMA IF EXISTS " + PostgresSandbox.quote(schema) + " CASCADE"
					: "DROP DATABASE IF EXISTS " + (isSqlServer(database) ? SqlServerSandbox.quote(schema) : quote(schema)));
		}
		catch (SQLException | RuntimeException e) {
			log.error("샌드박스 스키마 {}를 지우지 못했습니다. 나중에 다시 지웁니다.", schema, e);
		}
	}

	private void requireCloneable(Connection connection, String sourceSchema, String table) throws SQLException {
		String sql = "SELECT TABLE_ROWS FROM information_schema.TABLES "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND TABLE_TYPE = 'BASE TABLE'";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, sourceSchema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new SandboxSkippedException("뷰이거나 없는 테이블이라 복제할 수 없습니다: " + table);
				}
				if (rs.getLong(1) > maxCloneRows) {
					throw new SandboxSkippedException(
							String.format("%s 테이블이 약 %,d행으로 복제 상한 %,d행을 넘습니다.", table, rs.getLong(1), maxCloneRows));
				}
			}
		}
	}

	private void analyze(Statement statement, String schema, Collection<String> tables) throws SQLException {
		statement.execute("ANALYZE TABLE "
				+ tables.stream().map(table -> quote(schema) + "." + quote(table)).collect(Collectors.joining(", ")));
	}

	static String quote(String identifier) {
		return "`" + identifier.replace("`", "``") + "`";
	}

}
