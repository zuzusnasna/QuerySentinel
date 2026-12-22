package com.querysentinel.common;

import jakarta.annotation.PreDestroy;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 이 서버가 살아 있다고 알리고, 다른 서버가 살아 있는지 본다. 시각은 서버마다 다를 수 있어 DB 시계를 쓴다. */
@Component
public class AppInstance {

	private static final int DEAD_AFTER_SECONDS = 60;

	private final String id = UUID.randomUUID().toString();

	private final JdbcClient jdbc;

	AppInstance(JdbcClient jdbc) {
		this.jdbc = jdbc;
		beat();
	}

	public String id() {
		return id;
	}

	@Scheduled(fixedDelay = 15_000, initialDelay = 15_000)
	void beat() {
		jdbc.sql("INSERT INTO app_instance (id, seen_at) VALUES (?, NOW(3)) ON DUPLICATE KEY UPDATE seen_at = NOW(3)")
			.param(id)
			.update();
	}

	public Set<String> alive() {
		return new HashSet<>(jdbc.sql("SELECT id FROM app_instance WHERE seen_at > NOW(3) - INTERVAL ? SECOND")
			.param(DEAD_AFTER_SECONDS)
			.query(String.class)
			.list());
	}

	/** 정상으로 끝날 때는 기다리지 않고 바로 넘긴다. */
	@PreDestroy
	void leave() {
		try {
			jdbc.sql("DELETE FROM app_instance WHERE id = ? OR seen_at < NOW(3) - INTERVAL 1 DAY").param(id).update();
		}
		catch (DataAccessException e) {
			// DB가 먼저 꺼졌으면 신호가 끊긴 것으로 처리된다
		}
	}

}
