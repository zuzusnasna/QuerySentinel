package com.querysentinel.common;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 도구 DB가 아닌 접속(대상, 샌드박스). DataSource 빈으로 등록하면 JPA의 기본 DataSource 설정이
 * 꺼지므로 별도 타입으로 감싼다.
 */
public class SqlDatabase implements AutoCloseable {

	private static final Pattern DATABASE_NAME = Pattern.compile(";databaseName=([^;]+)");

	private final HikariDataSource dataSource;

	/** MySQL과 MariaDB는 주소가 같아, 처음 접속할 때까지 null이다 */
	private volatile Engine engine;

	/** SQL Server의 주소에 적힌 데이터베이스. 다른 DB면 null */
	private final String catalog;

	private final String username;

	/** @param readOnly PostgreSQL이면 이 접속의 모든 문장을 읽기 전용으로 실행한다 */
	public SqlDatabase(String poolName, String url, String username, String password, boolean readOnly) {
		this.engine = Engine.ofUrl(url) == Engine.MYSQL ? null : Engine.ofUrl(url);
		Matcher name = DATABASE_NAME.matcher(url);
		this.catalog = engine == Engine.SQLSERVER && name.find() ? name.group(1) : null;
		this.username = username;
		HikariConfig config = new HikariConfig();
		config.setPoolName(poolName);
		config.setJdbcUrl(url);
		// 샌드박스 데이터베이스로 옮겼던 연결을 풀에 돌려줄 때 되돌리게 한다
		config.setCatalog(catalog);
		config.setUsername(username);
		config.setPassword(password);
		config.setMaximumPoolSize(3);
		config.setMinimumIdle(0);
		config.setConnectionTimeout(5000);
		// DB가 꺼져 있어도 앱은 뜨고, 상태 화면에서 DOWN으로 보이게 한다
		config.setInitializationFailTimeout(-1);
		if (Engine.ofUrl(url) == Engine.POSTGRES) {
			config.setReadOnly(readOnly);
			config.addDataSourceProperty("readOnlyMode", "always");
		}
		this.dataSource = new HikariDataSource(config);
	}

	/** 접속하지 못하면 MySQL로 보고, 다음에 다시 확인한다. */
	public Engine engine() {
		if (engine == null) {
			try (Connection connection = dataSource.getConnection()) {
				engine = Engine.of(connection);
			}
			catch (SQLException e) {
				return Engine.MYSQL;
			}
		}
		return engine;
	}

	public Connection open() {
		try {
			return dataSource.getConnection();
		}
		catch (SQLException e) {
			throw new DatabaseUnavailableException(dataSource.getPoolName(), e);
		}
	}

	/** 스키마를 정한 연결. MySQL 드라이버의 Statement는 만들어질 때의 스키마를 쓰므로, 반드시 만들기 전에 정한다. */
	public Connection open(String schema) throws SQLException {
		Connection connection = open();
		try {
			if (engine == Engine.POSTGRES) {
				connection.setSchema(schema);
			}
			else if (engine() == Engine.ORACLE) {
				// 샌드박스는 샌드박스 계정 자신의 스키마다. 풀이 되돌리지 않으므로 매번 정한다
				connection.setSchema((schema.startsWith("sandbox_") ? username : schema).toUpperCase(Locale.ROOT));
			}
			else if (engine() == Engine.SQLSERVER) {
				// 스키마는 계정의 기본 스키마를 쓰고, 샌드박스만 데이터베이스를 옮긴다
				connection.setCatalog(schema.startsWith("sandbox_") ? schema : catalog);
			}
			else {
				connection.setCatalog(schema);
			}
			return connection;
		}
		catch (SQLException e) {
			connection.close();
			throw e;
		}
	}

	/** 결과가 커도 메모리에 쌓지 않고 나눠 읽게 한다. PostgreSQL은 트랜잭션 안에서만 나눠 준다. */
	public static void stream(Statement statement) throws SQLException {
		Engine engine = Engine.of(statement.getConnection());
		if (engine == Engine.POSTGRES) {
			statement.getConnection().setAutoCommit(false);
		}
		statement.setFetchSize(engine.isMysql() ? Integer.MIN_VALUE : 1000);
	}

	/** DB 서버의 고유 번호. 주소를 다르게 적었어도 같은 서버인지 알 수 있다. */
	public String serverId() {
		try (Connection connection = open();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(switch (Engine.of(connection)) {
					case POSTGRES -> "SELECT system_identifier FROM pg_control_system()";
					case MARIADB -> "SELECT @@server_uid";
					case SQLSERVER -> "SELECT CONVERT(nvarchar(128), SERVERPROPERTY('ServerName'))";
					case ORACLE -> "SELECT SYS_CONTEXT('USERENV', 'SERVER_HOST') || '/' || SYS_CONTEXT('USERENV', 'CON_NAME') FROM dual";
					case MYSQL -> "SELECT @@server_uuid";
				})) {
			rs.next();
			return rs.getString(1);
		}
		catch (SQLException e) {
			throw new DatabaseUnavailableException(dataSource.getPoolName(), e);
		}
	}

	@Override
	public void close() {
		dataSource.close();
	}

}
