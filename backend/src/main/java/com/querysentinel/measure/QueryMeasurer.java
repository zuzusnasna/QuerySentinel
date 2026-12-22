package com.querysentinel.measure;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.query.SelectParser;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 쿼리 하나를 실행해 계획, 시간, 조회 행 수를 잰다. 시간과 행 수는 클라이언트 시계가 아니라
 * performance_schema가 기록한 값을 쓴다.
 */
@Component
public class QueryMeasurer {

	private static final String LAST_SELECT = "SELECT ROWS_EXAMINED, TIMER_WAIT / 1e9 "
			+ "FROM performance_schema.events_statements_history "
			+ "WHERE THREAD_ID = PS_CURRENT_THREAD_ID() AND EVENT_NAME = 'statement/sql/select' "
			+ "ORDER BY EVENT_ID DESC LIMIT 1";

	/** 느린 쿼리를 여러 번 돌려 DB에 부담을 주지 않도록, 반복 측정에 쓴 시간이 이만큼 되면 멈춘다. */
	private static final double SAMPLING_BUDGET_MS = 3000;

	/** 앞의 측정 하나가 길어도 이 안에는 끝난다. */
	private static final Duration MAX_WAIT = Duration.ofMinutes(10);

	/** 동시에 재면 서로의 시간을 늘리므로 모든 서버를 통틀어 한 번에 하나만 측정한다. */
	private final ClusterLock locks;

	private final SchemaReader schemaReader;

	private final QsProperties.Measure settings;

	QueryMeasurer(ClusterLock locks, SchemaReader schemaReader, QsProperties properties) {
		this.locks = locks;
		this.schemaReader = schemaReader;
		this.settings = properties.measure();
	}

	public MeasuredValues measure(SqlDatabase database, String schema, String sql) {
		SelectParser.Parsed parsed = SelectParser.parse(sql);
		try (ClusterLock.Held turn = locks.tryAcquire(ClusterLock.Name.MEASURE, database.serverId(), MAX_WAIT)) {
			if (turn == null) {
				throw ApiException.conflict("다른 측정이 끝나지 않습니다. 잠시 뒤 다시 실행하세요.");
			}
			return measureAlone(database, schema, parsed);
		}
	}

	private MeasuredValues measureAlone(SqlDatabase database, String schema, SelectParser.Parsed parsed) {
		try (Connection connection = database.open()) {
			connection.setCatalog(schema);
			connection.setReadOnly(true);
			try (Statement statement = connection.createStatement()) {
				statement.setQueryTimeout(settings.timeoutSeconds());
				return measure(connection, statement, schema, parsed);
			}
			catch (SQLException e) {
				// 서버가 내려가는 중이면 쿼리가 중단됐다는 오류로 온다. 쿼리 탓으로 돌리지 않는다
				if (!connection.isValid(2)) {
					throw new DatabaseUnavailableException(schema, e);
				}
				throw e;
			}
		}
		catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("08")) {
				throw new DatabaseUnavailableException(schema, e);
			}
			String reason = e instanceof SQLTimeoutException
					? "제한 시간 " + settings.timeoutSeconds() + "초를 넘었습니다."
					: e.getMessage();
			throw new MeasurementFailedException(reason, e);
		}
	}

	private MeasuredValues measure(Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		List<PlanRow> plan = explain(statement, parsed.sql());
		List<IndexInfo> indexes = schemaReader.read(connection, schema, parsed.tables())
			.values()
			.stream()
			.flatMap(table -> table.indexes().stream())
			.toList();

		long rowsReturned = run(statement, parsed.sql());
		double[] times = new double[settings.samples()];
		long[] rows = new long[settings.samples()];
		int count = 0;
		for (double spent = 0; count < settings.samples() && spent < SAMPLING_BUDGET_MS; count++) {
			run(statement, parsed.sql());
			try (ResultSet rs = statement.executeQuery(LAST_SELECT)) {
				if (!rs.next()) {
					throw new SQLException("performance_schema에서 실행 기록을 찾지 못했습니다.");
				}
				rows[count] = rs.getLong(1);
				times[count] = rs.getDouble(2);
				spent += times[count];
			}
		}
		Arrays.sort(times, 0, count);
		Arrays.sort(rows, 0, count);
		int middle = count / 2;
		return new MeasuredValues(times[middle], times[0], times[count - 1], rows[middle], rowsReturned, plan,
				analyze(statement, parsed.sql()), indexes, count);
	}

	private List<PlanRow> explain(Statement statement, String sql) throws SQLException {
		List<PlanRow> plan = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery("EXPLAIN FORMAT=TRADITIONAL " + sql)) {
			while (rs.next()) {
				String rows = rs.getString("rows");
				String filtered = rs.getString("filtered");
				plan.add(new PlanRow(rs.getString("select_type"), rs.getString("table"), rs.getString("type"),
						rs.getString("possible_keys"), rs.getString("key"), rows == null ? null : Long.valueOf(rows),
						filtered == null ? null : Double.valueOf(filtered), rs.getString("Extra")));
			}
		}
		return plan;
	}

	/** 화면에 근거로 보여주는 부가 정보라, 실패해도 측정 자체는 유효하다. */
	private String analyze(Statement statement, String sql) {
		try (ResultSet rs = statement.executeQuery("EXPLAIN ANALYZE " + sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
		catch (SQLException e) {
			return null;
		}
	}

	private long run(Statement statement, String sql) throws SQLException {
		// 결과가 커도 메모리에 쌓지 않도록 한 행씩 읽는다
		statement.setFetchSize(Integer.MIN_VALUE);
		try (ResultSet rs = statement.executeQuery(sql)) {
			long count = 0;
			while (rs.next()) {
				count++;
			}
			return count;
		}
		finally {
			statement.setFetchSize(0);
		}
	}

}
