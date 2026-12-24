package com.querysentinel.dashboard;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {

	private static final Duration REUSE = Duration.ofSeconds(5);

	private static final String NOT_SET = "NOT_SET";

	/** 팀마다 하나. 한 팀의 DB가 느려도 다른 팀이 기다리지 않게 따로 잠근다. */
	private static class Last {

		private Map<String, String> result;

		private long checkedAt;

	}

	private final Map<Long, Last> lastByTeam = new ConcurrentHashMap<>();

	private final DataSource toolDataSource;

	private final TeamDatabases databases;

	HealthController(DataSource toolDataSource, TeamDatabases databases) {
		this.toolDataSource = toolDataSource;
		this.databases = databases;
	}

	/** 열린 화면마다 계속 묻는다. 사람이 많아도 감시 대상 DB에 연결이 몰리지 않게 잠시 같은 답을 준다. 연결 전이라는 답은 연결하면 바로 바뀌어야 해서 다시 쓰지 않는다. */
	@GetMapping("/api/health/dependencies")
	Map<String, String> dependencies(@TeamId long teamId) {
		Last last = lastByTeam.computeIfAbsent(teamId, id -> new Last());
		synchronized (last) {
			if (last.result == null || last.result.containsValue(NOT_SET) || System.nanoTime() - last.checkedAt > REUSE.toNanos()) {
				last.result = probeAll(teamId);
				last.checkedAt = System.nanoTime();
			}
			return last.result;
		}
	}

	private Map<String, String> probeAll(long teamId) {
		boolean connected = databases.isConnected(teamId);
		Map<String, String> result = new LinkedHashMap<>();
		result.put("tool", probe(toolDataSource::getConnection));
		result.put("target", connected ? probe(() -> databases.of(teamId).target().open()) : NOT_SET);
		result.put("sandbox", connected ? probe(() -> databases.of(teamId).sandbox().open()) : NOT_SET);
		return result;
	}

	private String probe(ConnectionSource source) {
		try (Connection connection = source.open()) {
			return connection.isValid(2) ? "UP" : "DOWN";
		}
		catch (SQLException | DatabaseUnavailableException | ApiException e) {
			return "DOWN";
		}
	}

	private interface ConnectionSource {

		Connection open() throws SQLException;

	}

}
