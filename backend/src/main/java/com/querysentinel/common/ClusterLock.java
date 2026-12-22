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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.stereotype.Component;

/**
 * 서버를 여러 대 띄워도 한 곳에서만 하도록, 도구 DB의 GET_LOCK으로 잠근다. 서버가 죽으면 연결이 끊겨 저절로 풀린다.
 * 범위(scope)가 다르면 동시에 잡을 수 있다. 같은 앱 안의 순서는 먼저 정하므로, 기다리는 요청이 많아도 연결은 이름과
 * 범위마다 하나만 쓴다.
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

	/** 범위가 없는 잠금 */
	public static final String GLOBAL = "";

	private final Map<String, ReentrantLock> local = new ConcurrentHashMap<>();

	/** 이름마다 동시에 쓸 연결 수. 이름별로 나눠, CHECK를 잡은 작업들이 MEASURE에 쓸 연결까지 차지해 서로 기다리는 일을 막는다. */
	private final Map<Name, Semaphore> permits = new EnumMap<>(Name.class);

	private final HikariDataSource connections;

	ClusterLock(DataSourceProperties tool, QsProperties properties) {
		int parallel = properties.measure().parallelServers();
		HikariConfig config = new HikariConfig();
		config.setPoolName("lock");
		config.setJdbcUrl(tool.determineUrl());
		config.setUsername(tool.determineUsername());
		config.setPassword(tool.determinePassword());
		config.setMaximumPoolSize(Name.values().length * parallel);
		config.setMinimumIdle(0);
		config.setConnectionTimeout(5000);
		config.setInitializationFailTimeout(-1);
		this.connections = new HikariDataSource(config);
		for (Name name : Name.values()) {
			permits.put(name, new Semaphore(parallel, true));
		}
	}

	/** 잡고 있는 동안만 연다. 닫으면 풀린다. */
	public interface Held extends AutoCloseable {

		@Override
		void close();

	}

	/** @param scope 같은 이름이라도 범위가 다르면 따로 잠근다. @return 그동안 잡지 못했으면 null */
	public Held tryAcquire(Name name, String scope, Duration wait) {
		long deadline = System.nanoTime() + wait.toNanos();
		ReentrantLock mine = local.computeIfAbsent(name + ":" + scope, key -> new ReentrantLock(true));
		Semaphore permit = permits.get(name);
		boolean locked = false;
		boolean permitted = false;
		Held held = null;
		try {
			locked = mine.tryLock(wait.toNanos(), TimeUnit.NANOSECONDS);
			permitted = locked && permit.tryAcquire(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
			if (permitted) {
				held = acquireShared(name, scope, Duration.ofNanos(Math.max(0, deadline - System.nanoTime())), () -> {
					permit.release();
					mine.unlock();
				});
			}
			return held;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
		catch (SQLException e) {
			throw new DatabaseUnavailableException("도구", e);
		}
		finally {
			if (held == null && permitted) {
				permit.release();
			}
			if (held == null && locked) {
				mine.unlock();
			}
		}
	}

	private Held acquireShared(Name name, String scope, Duration wait, Runnable releaseLocal) throws SQLException {
		Connection connection = connections.getConnection();
		boolean acquired = false;
		try {
			acquired = call(connection, "SELECT GET_LOCK(CONCAT('qs:', ?, ':', MD5(CONCAT(?, ':', DATABASE()))), ?)", name, scope,
					wait.toMillis() / 1000.0);
		}
		finally {
			if (!acquired) {
				connection.close();
			}
		}
		return !acquired ? null : () -> {
			try {
				release(connection, name, scope);
			}
			finally {
				releaseLocal.run();
			}
		};
	}

	/** 풀지 못한 연결을 되돌려 놓으면 잠긴 채로 남으므로 버린다. 연결이 끊기면 DB가 푼다. */
	private void release(Connection connection, Name name, String scope) {
		try (connection) {
			if (!call(connection, "SELECT RELEASE_LOCK(CONCAT('qs:', ?, ':', MD5(CONCAT(?, ':', DATABASE()))))", name, scope, null)) {
				connections.evictConnection(connection);
			}
		}
		catch (SQLException e) {
			connections.evictConnection(connection);
		}
	}

	private static boolean call(Connection connection, String sql, Name name, String scope, Double seconds) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, name.name());
			statement.setString(2, scope);
			if (seconds != null) {
				statement.setDouble(3, seconds);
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
