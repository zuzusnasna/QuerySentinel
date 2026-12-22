package com.querysentinel.common;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {

	private final DataSource toolDataSource;

	private final SqlDatabase targetDatabase;

	private final SqlDatabase sandboxDatabase;

	HealthController(DataSource toolDataSource, SqlDatabase targetDatabase, SqlDatabase sandboxDatabase) {
		this.toolDataSource = toolDataSource;
		this.targetDatabase = targetDatabase;
		this.sandboxDatabase = sandboxDatabase;
	}

	@GetMapping("/api/health/dependencies")
	Map<String, String> dependencies() {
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
