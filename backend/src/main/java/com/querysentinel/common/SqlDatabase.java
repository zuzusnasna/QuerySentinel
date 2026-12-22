package com.querysentinel.common;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 도구 DB가 아닌 접속(대상, 샌드박스). DataSource 빈으로 등록하면 JPA의 기본 DataSource 설정이
 * 꺼지므로 별도 타입으로 감싼다.
 */
public class SqlDatabase implements AutoCloseable {

	private final HikariDataSource dataSource;

	public SqlDatabase(String poolName, String url, String username, String password) {
		HikariConfig config = new HikariConfig();
		config.setPoolName(poolName);
		config.setJdbcUrl(url);
		config.setUsername(username);
		config.setPassword(password);
		config.setMaximumPoolSize(3);
		config.setMinimumIdle(0);
		config.setConnectionTimeout(5000);
		// DB가 꺼져 있어도 앱은 뜨고, 상태 화면에서 DOWN으로 보이게 한다
		config.setInitializationFailTimeout(-1);
		this.dataSource = new HikariDataSource(config);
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
			connection.setCatalog(schema);
			return connection;
		}
		catch (SQLException e) {
			connection.close();
			throw e;
		}
	}

	/** MySQL 서버의 고유 번호. 주소를 다르게 적었어도 같은 서버인지 알 수 있다. */
	public String serverId() {
		try (Connection connection = open();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT @@server_uuid")) {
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
