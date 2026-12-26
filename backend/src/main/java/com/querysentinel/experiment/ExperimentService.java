package com.querysentinel.experiment;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.AppInstance;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.experiment.Experiment.Kind;
import com.querysentinel.experiment.Experiment.Status;
import com.querysentinel.judge.RegressionJudge;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.common.InvalidSqlException;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.sandbox.ImpactProbe;
import com.querysentinel.sandbox.RowMultiplier;
import com.querysentinel.sandbox.SandboxRunner;
import com.querysentinel.sandbox.SandboxSchema;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 스키마 변경이나 데이터 증가를 복제한 임시 스키마에서 먼저 일으켜, 감시 쿼리들이 어떻게 되는지 잰다. */
@Service
class ExperimentService {

	private static final int MAX_QUERIES = 20;

	private final ExperimentRepository experiments;

	private final QueryService queries;

	private final SchemaReader schemaReader;

	private final TeamDatabases databases;

	private final SandboxRunner runner;

	private final ClusterLock locks;

	private final AppInstance instance;

	private final SandboxSchema sandbox;

	private final ImpactProbe impactProbe;

	private final RowMultiplier rows;

	private final RegressionJudge regressionJudge;

	private final GrowthJudge growthJudge;

	private final long maxGrownRows;

	ExperimentService(ExperimentRepository experiments, QueryService queries, SchemaReader schemaReader,
			TeamDatabases databases, ClusterLock locks, AppInstance instance, SandboxRunner runner, SandboxSchema sandbox, ImpactProbe impactProbe,
			RowMultiplier rows, RegressionJudge regressionJudge, GrowthJudge growthJudge, QsProperties properties) {
		this.experiments = experiments;
		this.queries = queries;
		this.schemaReader = schemaReader;
		this.databases = databases;
		this.runner = runner;
		this.locks = locks;
		this.instance = instance;
		this.sandbox = sandbox;
		this.impactProbe = impactProbe;
		this.rows = rows;
		this.regressionJudge = regressionJudge;
		this.growthJudge = growthJudge;
		this.maxGrownRows = properties.growth().maxRows();
	}

	/** 꺼진 서버가 맡았던 실험을 실패로 바꾼다. */
	@Scheduled(fixedDelay = 30_000)
	void recoverInterrupted() {
		Set<String> alive = instance.alive();
		for (Experiment running : experiments.findByStatusIn(Status.IN_PROGRESS)) {
			if (!alive.contains(running.getInstanceId())) {
				running.finish(Status.FAILED, "시험 중에 서버가 꺼졌습니다. 다시 실행하세요.");
				experiments.save(running);
			}
		}
	}

	Experiment get(long teamId, long id) {
		return experiments.findByIdAndTeamId(id, teamId)
			.orElseThrow(() -> ApiException.notFound("시험을 찾을 수 없습니다: " + id));
	}

	List<Experiment> recent(long teamId, Kind kind) {
		return experiments.findTop10ByTeamIdAndKindOrderByIdDesc(teamId, kind);
	}

	Experiment tryDdl(long teamId, String input) {
		Engine engine = databases.of(teamId).engine();
		SchemaChange change = (engine == Engine.POSTGRES ? postgresChange(teamId, input) : SchemaChange.parse(input))
			.orElseThrow(() -> ApiException.badRequest(
					"인덱스 추가·삭제·이름 변경·숨김, 컬럼 추가·변경·삭제를 하는 문장 하나만 시험할 수 있습니다. 주석과 표현식은 쓸 수 없습니다."));
		if (readTables(databases.of(teamId), List.of(change.table())).isEmpty()) {
			throw ApiException.badRequest("대상 DB에 없는 테이블입니다: " + change.table());
		}
		List<MonitoredQuery> affected = queries.findAll(teamId)
			.stream()
			.filter(query -> ImpactProbe.tables(query).contains(change.table()))
			.toList();
		if (affected.isEmpty()) {
			throw ApiException.conflict(change.table() + " 테이블을 쓰는 감시 쿼리가 없어 영향을 측정할 수 없습니다.");
		}
		return start(teamId, Experiment.ddl(engine.showDdl(change.ddl())), (database, experiment) -> runDdl(database, experiment, change, affected));
	}

	private Optional<SchemaChange> postgresChange(long teamId, String input) {
		try {
			String ddl = Engine.POSTGRES.read(input);
			Optional<SchemaChange> change = SchemaChange.droppedIndex(ddl)
				.map(index -> new SchemaChange(tableOf(databases.of(teamId), index), index))
				.map(drop -> new SchemaChange(drop.table(), "DROP INDEX `" + drop.ddl() + "` ON `" + drop.table() + "`"))
				.or(() -> SchemaChange.parsePostgres(ddl));
			change.ifPresent(each -> Engine.POSTGRES.ddl(each.ddl()));
			return change;
		}
		catch (InvalidSqlException e) {
			throw ApiException.badRequest(e.getMessage());
		}
	}

	private String tableOf(TeamDatabase database, String index) {
		try (Connection connection = database.target().open()) {
			return schemaReader.read(connection, database.schema(), schemaReader.tableNames(connection, database.schema()))
				.values()
				.stream()
				.filter(table -> table.indexes().stream().anyMatch(each -> each.name().equalsIgnoreCase(index)))
				.map(TableInfo::name)
				.findFirst()
				.orElseThrow(() -> ApiException.badRequest("대상 DB에 없거나 기본 키인 인덱스입니다: " + index));
		}
		catch (SQLException e) {
			throw new IllegalStateException("대상 스키마를 읽지 못했습니다.", e);
		}
	}

	Experiment tryGrowth(long teamId, int factor) {
		List<MonitoredQuery> all = queries.findAll(teamId);
		if (all.isEmpty()) {
			throw ApiException.conflict("감시 중인 쿼리가 없습니다. 먼저 쿼리를 등록하세요.");
		}
		return start(teamId, Experiment.growth(factor), (database, experiment) -> runGrowth(database, experiment, factor, all));
	}

	private interface Body {

		void run(TeamDatabase database, Experiment experiment) throws SQLException;

	}

	private Experiment start(long teamId, Experiment requested, Body body) {
		try (ClusterLock.Held turn = locks.tryAcquire(ClusterLock.Name.REQUEST, ClusterLock.GLOBAL, Duration.ofSeconds(5))) {
			if (turn == null) {
				throw ApiException.tooManyRequests("요청이 몰렸습니다. 잠시 뒤 다시 실행하세요.");
			}
			return accept(teamId, requested, body);
		}
	}

	private Experiment accept(long teamId, Experiment requested, Body body) {
		if (experiments.existsByTeamIdAndStatusIn(teamId, Status.IN_PROGRESS)) {
			throw ApiException.conflict("다른 시험이 진행 중입니다. 끝난 뒤 다시 실행하세요.");
		}
		requested.assignTo(teamId, instance.id());
		Experiment saved = experiments.save(requested);
		runner.submit(() -> {
			Experiment running = get(teamId, saved.getId());
			runner.run(teamId, key(running), () -> {
				running.start();
				experiments.save(running);
			}, database -> body.run(database, running))
				.ifPresent(failure -> running.finish(failure.skipped() ? Status.SKIPPED : Status.FAILED,
						failure.message()));
			experiments.save(running);
		});
		return saved;
	}

	private void runDdl(TeamDatabase database, Experiment experiment, SchemaChange change, List<MonitoredQuery> affected)
			throws SQLException {
		List<String> notes = new ArrayList<>();
		List<MonitoredQuery> measured = limit(affected, notes);
		Set<String> tables = tablesOf(measured);
		String schema = sandbox.create(database, key(experiment), tables);
		List<ImpactProbe.Before> before = impactProbe.measure(database, measured, schema);
		Double writeBefore = rows.insertMs(database, schema, change.table());
		long sizeBefore = sandbox.indexBytes(database, schema);

		sandbox.applyDdl(database, schema, change.ddl(), tables);

		experiment.recordCost(sandbox.indexBytes(database, schema) - sizeBefore, writeBefore,
				rows.insertMs(database, schema, change.table()));
		experiment.complete(impactProbe.compare(database, before, schema,
				(was, now) -> ImpactProbe.ignoringNoise(regressionJudge.judge(was, now))), notes);
	}

	private void runGrowth(TeamDatabase database, Experiment experiment, int factor, List<MonitoredQuery> all) throws SQLException {
		List<String> notes = new ArrayList<>();
		List<MonitoredQuery> measured = limit(all, notes);
		Set<String> tables = tablesOf(measured);
		String schema = sandbox.create(database, key(experiment), tables);
		List<ImpactProbe.Before> before = impactProbe.measure(database, measured, schema);

		for (TableInfo table : readTables(database, tables).values()) {
			if (table.estimatedRows() * factor > maxGrownRows) {
				notes.add(String.format("%s 테이블은 늘리면 상한 %,d행을 넘어 그대로 두었습니다.", table.name(), maxGrownRows));
			}
			else if (!rows.multiply(database, schema, table.name(), factor)) {
				notes.add(table.name() + " 테이블은 정수 기본 키가 없거나 다른 유니크 인덱스가 있어 그대로 두었습니다.");
			}
		}
		experiment.complete(impactProbe.compare(database, before, schema,
				(was, now) -> growthJudge.judge(factor, was, now)), notes);
	}

	private static String key(Experiment experiment) {
		return "e" + experiment.getId();
	}

	private static List<MonitoredQuery> limit(List<MonitoredQuery> all, List<String> notes) {
		if (all.size() <= MAX_QUERIES) {
			return all;
		}
		notes.add("감시 쿼리 " + all.size() + "개 가운데 먼저 등록한 " + MAX_QUERIES + "개만 측정했습니다.");
		return all.subList(0, MAX_QUERIES);
	}

	private static Set<String> tablesOf(List<MonitoredQuery> queries) {
		Set<String> tables = new TreeSet<>();
		queries.forEach(query -> tables.addAll(ImpactProbe.tables(query)));
		return tables;
	}

	private Map<String, TableInfo> readTables(TeamDatabase database, Collection<String> names) {
		try (Connection connection = database.target().open()) {
			return schemaReader.read(connection, database.schema(), names);
		}
		catch (SQLException e) {
			throw new IllegalStateException("대상 스키마를 읽지 못했습니다.", e);
		}
	}

}
