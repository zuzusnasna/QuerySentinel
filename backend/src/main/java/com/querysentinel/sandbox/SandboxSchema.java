package com.querysentinel.sandbox;

import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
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

/** 검증마다 쓰는 임시 스키마(sandbox_번호)를 만들고 지운다. 대상 스키마에서는 읽기만 한다. */
@Component
class SandboxSchema {

	private static final Logger log = LoggerFactory.getLogger(SandboxSchema.class);

	private static final String PREFIX = "sandbox_";

	private final SqlDatabase database;

	private final String sourceSchema;

	private final long maxCloneRows;

	SandboxSchema(SqlDatabase sandboxDatabase, QsProperties properties) {
		this.database = sandboxDatabase;
		this.sourceSchema = properties.target().schema();
		this.maxCloneRows = properties.sandbox().maxCloneRows();
	}

	String create(long verificationId, Collection<String> tables) throws SQLException {
		String schema = PREFIX + verificationId;
		try (Connection connection = database.open(); Statement statement = connection.createStatement()) {
			for (String table : tables) {
				requireCloneable(connection, table);
			}
			statement.execute("DROP DATABASE IF EXISTS " + quote(schema));
			statement.execute("CREATE DATABASE " + quote(schema));
			for (String table : tables) {
				String source = quote(sourceSchema) + "." + quote(table);
				String copy = quote(schema) + "." + quote(table);
				String columns = storedColumns(connection, table);
				statement.execute("CREATE TABLE " + copy + " LIKE " + source);
				statement.execute("INSERT INTO " + copy + " (" + columns + ") SELECT " + columns + " FROM " + source);
			}
			analyze(statement, schema, tables);
		}
		return schema;
	}

	void applyDdl(String schema, String ddl, Collection<String> tables) throws SQLException {
		try (Connection connection = database.open(); Statement statement = connection.createStatement()) {
			connection.setCatalog(schema);
			statement.execute(ddl);
			analyze(statement, schema, tables);
		}
	}

	/** 테이블들의 보조 인덱스 크기 합. 통계 캐시를 끄고 읽는다. */
	long indexBytes(String schema) throws SQLException {
		try (Connection connection = database.open(); Statement statement = connection.createStatement()) {
			statement.execute("SET SESSION information_schema_stats_expiry = 0");
			try (ResultSet rs = statement.executeQuery(
					"SELECT SUM(INDEX_LENGTH) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '" + schema + "'")) {
				rs.next();
				return rs.getLong(1);
			}
		}
	}

	void drop(long verificationId) {
		dropSchema(PREFIX + verificationId);
	}

	/** 서버가 검증 도중 꺼졌을 때 남은 임시 스키마를 지운다. */
	void dropLeftovers() {
		List<String> leftovers = new ArrayList<>();
		try (Connection connection = database.open();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SHOW DATABASES LIKE 'sandbox\\_%'")) {
			while (rs.next()) {
				leftovers.add(rs.getString(1));
			}
		}
		catch (SQLException e) {
			log.warn("남은 샌드박스 스키마를 확인하지 못했습니다.", e);
		}
		leftovers.stream().filter(name -> name.matches(PREFIX + "\\d+")).forEach(this::dropSchema);
	}

	private void dropSchema(String schema) {
		try (Connection connection = database.open(); Statement statement = connection.createStatement()) {
			statement.execute("DROP DATABASE IF EXISTS " + quote(schema));
		}
		catch (SQLException | RuntimeException e) {
			log.error("샌드박스 스키마 {}를 지우지 못했습니다. 다음 시작 때 다시 지웁니다.", schema, e);
		}
	}

	private void requireCloneable(Connection connection, String table) throws SQLException {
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

	/** 생성 컬럼에는 값을 넣을 수 없어 뺀다. */
	private String storedColumns(Connection connection, String table) throws SQLException {
		String sql = "SELECT COLUMN_NAME FROM information_schema.COLUMNS "
				+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND GENERATION_EXPRESSION = '' ORDER BY ORDINAL_POSITION";
		List<String> columns = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, sourceSchema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					columns.add(quote(rs.getString(1)));
				}
			}
		}
		return String.join(", ", columns);
	}

	private void analyze(Statement statement, String schema, Collection<String> tables) throws SQLException {
		statement.execute("ANALYZE TABLE "
				+ tables.stream().map(table -> quote(schema) + "." + quote(table)).collect(Collectors.joining(", ")));
	}

	private static String quote(String identifier) {
		return "`" + identifier.replace("`", "``") + "`";
	}

}
