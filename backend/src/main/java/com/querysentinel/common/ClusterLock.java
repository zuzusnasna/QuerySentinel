package com.querysentinel.common;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.stereotype.Component;

/**
 * 서버를 여러 대 띄워도 한 곳에서만 하도록, 도구 DB의 GET_LOCK으로 잠근다. 서버가 죽으면 연결이 끊겨 저절로 풀린다.
 * 같은 서버 안의 순서는 먼저 정하므로, 기다리는 요청이 많아도 연결은 이름마다 하나만 쓴다.
 */
@Component
public class ClusterLock {

	public enum Name {

		/** 점검 한 번 또는 전체 점검 */
		CHECK,
		/** 임시 스키마를 만들고 지우는 작업 */
		SANDBOX,
		/** 쿼리 하나의 측정. CHECK나 SANDBOX를 잡은 채로 잡는다 */
		MEASURE,
		/** 작업을 새로 받을지 정하는 동안 */
		REQUEST

	}

	private final Map<Name, ReentrantLock> local = new EnumMap<>(Name.class);

	private final HikariDataSource connections;

	ClusterLock(DataSourceProperties tool) {
		HikariConfig config = new HikariConfig();
		config.setPoolName("lock");
		config.setJdbcUrl(tool.determineUrl());
		config.setUsername(tool.determineUsername());
		config.setPassword(tool.determinePassword());
		config.setMaximumPoolSize(Name.values().length);
		config.setMinimumIdle(0);
		config.setConnectionTimeout(5000);
		config.setInitializationFailTimeout(-1);
		this.connections = new HikariDataSource(config);
		for (Name name : Name.values()) {
			local.put(name, new ReentrantLock(true));
		}
	}

	/** 잡고 있는 동안만 연다. 닫으면 풀린다. */
	public interface Held extends AutoCloseable {

		@Override
		void close();

	}

	/** @return 그동안 잡지 못했으면 null */
	public Held tryAcquire(Name name, Duration wait) {
		long deadline = System.nanoTime() + wait.toNanos();
		ReentrantLock mine = local.get(name);
		boolean waited;
		try {
			waited = mine.tryLock(wait.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			waited = false;
		}
		if (!waited) {
			return null;
		}
		Held held = null;
		try {
			held = acquireShared(name, Duration.ofNanos(Math.max(0, deadline - System.nanoTime())), mine);
			return held;
		}
		catch (SQLException e) {
			throw new DatabaseUnavailableException("도구", e);
		}
		finally {
			if (held == null) {
				mine.unlock();
			}
		}
	}

	private Held acquireShared(Name name, Duration wait, ReentrantLock mine) throws SQLException {
		Connection connection = connections.getConnection();
		boolean acquired = false;
		try {
			acquired = call(connection, "SELECT GET_LOCK(LEFT(CONCAT('qs:', ?, ':', DATABASE()), 64), ?)", name,
					wait.toMillis() / 1000.0);
		}
		finally {
			if (!acquired) {
				connection.close();
			}
		}
		return !acquired ? null : () -> {
			try {
				release(connection, name);
			}
			finally {
				mine.unlock();
			}
		};
	}

	/** 풀지 못한 연결을 되돌려 놓으면 잠긴 채로 남으므로 버린다. 연결이 끊기면 DB가 푼다. */
	private void release(Connection connection, Name name) {
		try (connection) {
			if (!call(connection, "SELECT RELEASE_LOCK(LEFT(CONCAT('qs:', ?, ':', DATABASE()), 64))", name, null)) {
				connections.evictConnection(connection);
			}
		}
		catch (SQLException e) {
			connections.evictConnection(connection);
		}
	}

	private static boolean call(Connection connection, String sql, Name name, Double seconds) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, name.name());
			if (seconds != null) {
				statement.setDouble(2, seconds);
			}
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getInt(1) == 1;
			}
		}
	}

	@PreDestroy
	void close() {
		connections.close();
	}

}
