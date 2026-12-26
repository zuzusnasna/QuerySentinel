package com.querysentinel.advisor;

import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.query.SelectParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 평가 도구가 PostgreSQL을 백엔드와 똑같이 읽고 재도록 LlmBridge가 부른다. 테스트가 아니다. */
final class PostgresBridge {

	private static final int TIMEOUT_SECONDS = 30;

	private static SqlDatabase database;

	private PostgresBridge() {
	}

	/** @param sql 도구 안의 표기로 바꾼 쿼리 */
	static Map<String, Object> answer(JsonNode request, String sql) throws Exception {
		if (database == null) {
			database = new SqlDatabase("eval", request.get("url").asString(), "postgres", request.get("password").asString(), false);
		}
		String schema = request.get("schema").asString();
		try (Connection connection = database.open(schema)) {
			return switch (request.get("op").asString()) {
				case "pgTables" -> Map.of("tables", new SchemaReader().read(connection, schema, SelectParser.parse(sql).tables()).values());
				case "pgRun" -> run(connection, request.get("statement").asString());
				case "pgMeasure" -> measure(connection, schema, sql, request.get("samples").asInt());
				default -> throw new IllegalArgumentException("모르는 op");
			};
		}
		catch (SQLException e) {
			return Map.of("sqlError", e.getMessage());
		}
	}

	private static Map<String, Object> run(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(TIMEOUT_SECONDS * 4);
			List<List<String>> rows = new ArrayList<>();
			if (statement.execute(sql)) {
				try (ResultSet rs = statement.getResultSet()) {
					while (rs.next()) {
						rows.add(row(rs));
					}
				}
			}
			return Map.of("rows", rows);
		}
	}

	private static List<String> row(ResultSet rs) throws SQLException {
		List<String> row = new ArrayList<>();
		for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
			row.add(String.valueOf(rs.getString(i)));
		}
		return row;
	}

	private static Map<String, Object> measure(Connection connection, String schema, String sql, int samples) throws Exception {
		MeasuredValues values;
		var constructor = QueryMeasurer.class.getDeclaredConstructors()[0];
		constructor.setAccessible(true);
		Object measurer = constructor.newInstance(null, new SchemaReader(),
				new QsProperties(null, null, null, new QsProperties.Measure(samples, TIMEOUT_SECONDS, 1), null, null, null, null, null),
				new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
		// 한 번에 하나만 재도록 잠그는 것은 도구 DB가 있어야 해서, 잠근 뒤의 메서드를 바로 부른다
		var method = QueryMeasurer.class.getDeclaredMethod("measureAlone", SqlDatabase.class, String.class, SelectParser.Parsed.class);
		method.setAccessible(true);
		try {
			values = (MeasuredValues) method.invoke(measurer, database, schema, SelectParser.parse(sql));
		}
		catch (java.lang.reflect.InvocationTargetException e) {
			return Map.of("sqlError", String.valueOf(e.getCause().getMessage()));
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("ms", values.execTimeMs());
		result.put("min_ms", values.minTimeMs());
		result.put("max_ms", values.maxTimeMs());
		result.put("examined", values.rowsExamined());
		result.put("reads", values.rowsExamined());
		result.put("rows", values.rowsReturned());
		result.put("plan", values.plan());
		result.put("tree", values.analyzeTree());
		result.put("result", fingerprint(connection, sql));
		return result;
	}

	/** 행 수, 순서와 무관한 해시, 순서까지 보는 해시 */
	private static List<Object> fingerprint(Connection connection, String sql) throws Exception {
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		List<String> hashes = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			SqlDatabase.stream(statement);
			try (ResultSet rs = statement.executeQuery(com.querysentinel.common.Engine.POSTGRES.write(sql))) {
				while (rs.next()) {
					hashes.add(HexFormat.of().formatHex(digest.digest(String.join("\u001f", row(rs)).getBytes(StandardCharsets.UTF_8)), 0, 8));
				}
			}
		}
		connection.rollback();
		connection.setAutoCommit(true);
		String ordered = String.join("", hashes);
		String sorted = String.join("", hashes.stream().sorted().toList());
		return List.of(hashes.size(), HexFormat.of().formatHex(digest.digest(sorted.getBytes(StandardCharsets.UTF_8)), 0, 8),
				HexFormat.of().formatHex(digest.digest(ordered.getBytes(StandardCharsets.UTF_8)), 0, 8));
	}

}
