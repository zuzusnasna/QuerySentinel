package com.querysentinel.common;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {

	private static final Duration REUSE = Duration.ofSeconds(5);

	private Map<String, String> last;

	private long checkedAt;

	private final DataSource toolDataSource;

	private final SqlDatabase targetDatabase;

	private final SqlDatabase sandboxDatabase;

	HealthController(DataSource toolDataSource, SqlDatabase targetDatabase, SqlDatabase sandboxDatabase) {
		this.toolDataSource = toolDataSource;
		this.targetDatabase = targetDatabase;
		this.sandboxDatabase = sandboxDatabase;
	}

	/** 열린 화면마다 계속 묻는다. 사람이 많아도 감시 대상 DB에 연결이 몰리지 않게 잠시 같은 답을 준다. */
	@GetMapping("/api/health/dependencies")
	synchronized Map<String, String> dependencies() {
		if (last == null || System.nanoTime() - checkedAt > REUSE.toNanos()) {
			last = probeAll();
			checkedAt = System.nanoTime();
		}
		return last;
	}

	private Map<String, String> probeAll() {
		Map<String, String> result = new LinkedHashMap<>();
		result.put("tool", probe(toolDataSource::getConnection));
		result.put("target", probe(targetDatabase::open));
		result.put("sandbox", probe(sandboxDatabase::open));
		return result;
	}

	private String probe(ConnectionSource source) {
		try (Connection connection = source.open()) {
			return connection.isValid(2) ? "UP" : "DOWN";
		}
		catch (SQLException | DatabaseUnavailableException e) {
			return "DOWN";
		}
	}

	private interface ConnectionSource {

		Connection open() throws SQLException;

	}

}
