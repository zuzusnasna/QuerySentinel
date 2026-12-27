package com.querysentinel.measure;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.query.SelectParser;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 쿼리 하나를 실행해 계획, 시간, 조회 행 수를 잰다. 시간과 행 수는 클라이언트 시계가 아니라
 * performance_schema가 기록한 값을, PostgreSQL이면 EXPLAIN ANALYZE의 값을 쓴다.
 */
@Component
public class QueryMeasurer {

	private static final String LAST_SELECT = "SELECT ROWS_EXAMINED, TIMER_WAIT / 1e9 "
			+ "FROM performance_schema.events_statements_history "
			+ "WHERE THREAD_ID = PS_CURRENT_THREAD_ID() AND EVENT_NAME = 'statement/sql/select' "
			+ "ORDER BY EVENT_ID DESC LIMIT 1";

	/** 제한 시간이 지나 취소됐을 때의 SQLSTATE */
	private static final String POSTGRES_CANCELED = "57014";

	/** 느린 쿼리를 여러 번 돌려 DB에 부담을 주지 않도록, 반복 측정에 쓴 시간이 이만큼 되면 멈춘다. */
	private static final double SAMPLING_BUDGET_MS = 3000;

	/** 앞의 측정 하나가 길어도 이 안에는 끝난다. */
	private static final Duration MAX_WAIT = Duration.ofMinutes(10);

	/** 동시에 재면 서로의 시간을 늘리므로 모든 서버를 통틀어 한 번에 하나만 측정한다. */
	private final ClusterLock locks;

	private final SchemaReader schemaReader;

	private final QsProperties.Measure settings;

	private final MeterRegistry meters;

	QueryMeasurer(ClusterLock locks, SchemaReader schemaReader, QsProperties properties, MeterRegistry meters) {
		this.meters = meters;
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
			// 차례를 기다린 시간은 빼고 잰다
			Timer.Sample sample = Timer.start(meters);
			String outcome = "failure";
			try {
				MeasuredValues values = measureAlone(database, schema, parsed);
				outcome = "success";
				return values;
			}
			finally {
				sample.stop(meters.timer("querysentinel.measure", "outcome", outcome));
			}
		}
	}

	private MeasuredValues measureAlone(SqlDatabase database, String schema, SelectParser.Parsed parsed) {
		try (Connection connection = database.open(schema)) {
			connection.setReadOnly(true);
			try (Statement statement = connection.createStatement()) {
				statement.setQueryTimeout(settings.timeoutSeconds());
				return switch (database.engine()) {
					case POSTGRES -> measurePostgres(database, connection, statement, schema, parsed);
					case MARIADB -> measureMariaDb(connection, statement, schema, parsed);
					case MYSQL -> measure(connection, statement, schema, parsed);
					case SQLSERVER -> measureSqlServer(connection, statement, schema, parsed);
					case ORACLE -> measureOracle(connection, statement, schema, parsed);
				};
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
			String reason = e instanceof SQLTimeoutException || POSTGRES_CANCELED.equals(e.getSQLState())
					? "제한 시간 " + settings.timeoutSeconds() + "초를 넘었습니다."
					: e.getMessage();
			throw new MeasurementFailedException(reason, e);
		}
	}

	private MeasuredValues measure(Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		List<PlanRow> plan = explain(statement, "EXPLAIN FORMAT=TRADITIONAL " + parsed.sql());
		List<IndexInfo> indexes = indexes(connection, schema, parsed);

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

	/** MariaDB는 performance_schema가 기본으로 꺼져 있어, ANALYZE가 실행하며 센 값을 쓴다. */
	private MeasuredValues measureMariaDb(Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		// EXTENDED를 붙여야 filtered 컬럼이 나온다
		// DERIVED는 MySQL에서 "읽은 행이 빠졌다"는 뜻으로 쓴다. MariaDB의 ANALYZE는 다 세므로 이름을 바꾼다
		List<PlanRow> plan = explain(statement, "EXPLAIN EXTENDED " + parsed.sql()).stream()
			.map(row -> row.selectType().endsWith("DERIVED") ? new PlanRow("MATERIALIZED", row.table(), row.accessType(),
					row.possibleKeys(), row.key(), row.rows(), row.filtered(), row.extra()) : row)
			.toList();
		List<IndexInfo> indexes = indexes(connection, schema, parsed);
		long rowsReturned = run(statement, parsed.sql());
		List<MariaDbAnalyze> samples = new ArrayList<>();
		String tree = null;
		for (double spent = 0; samples.size() < settings.samples() && spent < SAMPLING_BUDGET_MS;) {
			tree = text(statement, "ANALYZE FORMAT=JSON " + parsed.sql());
			samples.add(MariaDbAnalyze.parse(tree));
			spent += samples.getLast().timeMs();
		}
		double[] times = samples.stream().mapToDouble(MariaDbAnalyze::timeMs).sorted().toArray();
		long[] rows = samples.stream().mapToLong(MariaDbAnalyze::rowsExamined).sorted().toArray();
		return new MeasuredValues(times[times.length / 2], times[0], times[times.length - 1], rows[rows.length / 2], rowsReturned,
				plan, tree, indexes, samples.size());
	}

	/** 시간은 SQL Server가 ms 정수로만 알려 주어 도구에서 재고, 계획과 읽은 행은 STATISTICS XML로 한 번 읽는다. */
	private MeasuredValues measureSqlServer(Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		String sql = Engine.SQLSERVER.write(parsed.sql());
		List<IndexInfo> indexes = indexes(connection, schema, parsed);
		Map<String, IndexInfo> byName = new HashMap<>();
		indexes.forEach(index -> byName.merge(index.name(), index,
				(one, other) -> one.columns().size() >= other.columns().size() ? one : other));
		Set<String> primaryNames = SqlServerSchema.primaryNames(connection);

		SqlDatabase.stream(statement);
		long rowsReturned = 0;
		String xml = null;
		statement.execute("SET STATISTICS XML ON");
		try {
			boolean isRows = statement.execute(sql);
			while (isRows) {
				try (ResultSet rs = statement.getResultSet()) {
					boolean isPlan = rs.getMetaData().getColumnLabel(1).contains("Showplan");
					while (rs.next()) {
						if (isPlan) {
							xml = rs.getString(1);
						}
						else {
							rowsReturned++;
						}
					}
				}
				isRows = statement.getMoreResults();
			}
		}
		finally {
			// 풀에 돌려주는 연결에 설정이 남지 않게 한다
			statement.execute("SET STATISTICS XML OFF");
		}
		if (xml == null) {
			throw new SQLException("실행 계획을 받지 못했습니다. 계정에 SHOWPLAN 권한이 있는지 확인하세요.");
		}
		double[] times = sample(statement, sql);
		SqlServerPlan plan = SqlServerPlan.parse(xml, byName, primaryNames);
		return new MeasuredValues(times[times.length / 2], times[0], times[times.length - 1], plan.rowsExamined(), rowsReturned,
				plan.rows(), plan.tree(), indexes, times.length);
	}

	/** DB가 문장별 시간을 ms 아래로 알려 주지 않을 때 도구에서 잰 시간. 오름차순이다. */
	private double[] sample(Statement statement, String sql) throws SQLException {
		double[] times = new double[settings.samples()];
		int count = 0;
		for (double spent = 0; count < settings.samples() && spent < SAMPLING_BUDGET_MS; count++) {
			long started = System.nanoTime();
			try (ResultSet rs = statement.executeQuery(sql)) {
				while (rs.next()) {
					// 모두 읽어야 실행이 끝난다
				}
			}
			times[count] = (System.nanoTime() - started) / 1e6;
			spent += times[count];
		}
		Arrays.sort(times, 0, count);
		return Arrays.copyOf(times, count);
	}

	/** 연산마다의 실제 행 수는 statistics_level=ALL로 한 번 실행하고 v$sql_plan_statistics_all에서 읽는다. */
	private MeasuredValues measureOracle(Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		String sql = Engine.ORACLE.write(parsed.sql());
		List<IndexInfo> indexes = indexes(connection, schema, parsed);
		SqlDatabase.stream(statement);
		long rowsReturned = 0;
		OraclePlan plan;
		statement.execute("ALTER SESSION SET statistics_level = ALL");
		try {
			try (ResultSet rs = statement.executeQuery(sql)) {
				while (rs.next()) {
					rowsReturned++;
				}
			}
			// 바로 앞에 실행한 문장을 가리키므로, 다른 문장을 실행하기 전에 읽는다
			plan = OraclePlan.read(connection, schema, indexes);
		}
		finally {
			statement.execute("ALTER SESSION SET statistics_level = TYPICAL");
		}
		double[] times = sample(statement, sql);
		return new MeasuredValues(times[times.length / 2], times[0], times[times.length - 1], plan.rowsExamined(), rowsReturned,
				plan.rows(), plan.tree(), indexes, times.length);
	}

	private List<IndexInfo> indexes(Connection connection, String schema, SelectParser.Parsed parsed) throws SQLException {
		return schemaReader.read(connection, schema, parsed.tables())
			.values()
			.stream()
			.flatMap(table -> table.indexes().stream())
			.toList();
	}

	private MeasuredValues measurePostgres(SqlDatabase database, Connection connection, Statement statement, String schema,
			SelectParser.Parsed parsed) throws SQLException {
		String sql = Engine.POSTGRES.write(parsed.sql());
		List<IndexInfo> indexes = schemaReader.read(connection, schema, parsed.tables())
			.values()
			.stream()
			.flatMap(table -> table.indexes().stream())
			.toList();
		Map<String, IndexInfo> byName = new HashMap<>();
		// 기본 키는 테이블마다 이름이 PRIMARY라 구분할 수 없다. 가장 긴 것으로 봐서 한 행만 찾는다고 잘못 말하지 않게 한다
		indexes.forEach(index -> byName.merge(index.name(), index,
				(one, other) -> one.columns().size() >= other.columns().size() ? one : other));
		Set<String> primaryNames = PostgresSchema.primaryNames(connection, schema);

		SqlDatabase.stream(statement);
		long rowsReturned = 0;
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				rowsReturned++;
			}
		}
		List<PostgresPlan> samples = new ArrayList<>();
		for (double spent = 0; samples.size() < settings.samples() && spent < SAMPLING_BUDGET_MS;) {
			PostgresPlan sample = PostgresPlan.parse(text(statement, "EXPLAIN (ANALYZE, TIMING OFF, FORMAT JSON) " + sql), byName,
					primaryNames);
			samples.add(sample);
			spent += sample.timeMs();
		}
		double[] times = samples.stream().mapToDouble(PostgresPlan::timeMs).sorted().toArray();
		long[] rows = samples.stream().mapToLong(PostgresPlan::rowsExamined).sorted().toArray();
		return new MeasuredValues(times[times.length / 2], times[0], times[times.length - 1], rows[rows.length / 2], rowsReturned,
				samples.getLast().rows(), text(statement, "EXPLAIN (ANALYZE, BUFFERS) " + sql), indexes, samples.size());
	}

	private static String text(Statement statement, String explain) throws SQLException {
		List<String> lines = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(explain)) {
			while (rs.next()) {
				lines.add(rs.getString(1));
			}
		}
		return String.join("\n", lines);
	}

	private List<PlanRow> explain(Statement statement, String sql) throws SQLException {
		List<PlanRow> plan = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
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
