package com.querysentinel.schema;

import com.querysentinel.advisor.StaticReview;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SchemaController {

	private final TeamDatabases databases;

	private final SchemaReader schemaReader;

	private final QueryService queries;

	private final MeasurementRepository measurements;

	SchemaController(TeamDatabases databases, SchemaReader schemaReader, QueryService queries,
			MeasurementRepository measurements) {
		this.databases = databases;
		this.schemaReader = schemaReader;
		this.queries = queries;
		this.measurements = measurements;
	}

	@GetMapping("/api/schema/indexes")
	List<TableIndexes> indexes(@TeamId long teamId) throws SQLException {
		TableReaders readers = readers(teamId);
		TeamDatabase database = databases.of(teamId);
		try (Connection connection = database.target().open()) {
			Map<String, List<String>> hidden = schemaReader.hiddenIndexes(connection, database.schema());
			return schemaReader.read(connection, database.schema(), schemaReader.tableNames(connection, database.schema()))
				.values()
				.stream()
				.map(table -> toResponse(database.engine(), table, readers, hidden.getOrDefault(table.name(), List.of())))
				.toList();
		}
	}

	@GetMapping("/api/schema/index-usage")
	IndexUsage usage(@TeamId long teamId) throws SQLException {
		TableReaders readers = readers(teamId);
		TeamDatabase database = databases.of(teamId);
		Engine engine = database.engine();
		try (Connection connection = database.target().open()) {
			Map<String, TableInfo> tables = schemaReader.read(connection, database.schema(), schemaReader.tableNames(connection, database.schema()));
			IndexAnalyzer.Analysis found = IndexAnalyzer.analyze(connection, database.schema(), tables.values());
			List<UnusedRow> unused = found.unused()
				.stream()
				.map(index -> new UnusedRow(index.table(), index.name(), index.columns(),
						readers.using(index(tables.get(index.table()), index.name())),
						cleanup(engine, index.table(), index.name())))
				.toList();
			List<MergeRow> merges = found.merges()
				.stream()
				.map(merge -> new MergeRow(merge.table(), List.of(merge.first(), merge.second()), merge.columns(),
						engine.showDdl(StaticReview.createIndex(tables.get(merge.table()), merge.columns())),
						List.of(cleanup(engine, merge.table(), merge.first().name()).dropDdl(),
								cleanup(engine, merge.table(), merge.second().name()).dropDdl()),
						Stream.of(merge.first(), merge.second())
							.map(IndexAnalyzer.Used::name)
							.filter(name -> readers.using(index(tables.get(merge.table()), name)).isEmpty())
							.toList()))
				.toList();
			return new IndexUsage(found.unavailable(), found.since(), found.recent(), IndexAnalyzer.CAUTION, unused, merges);
		}
	}

	private static IndexInfo index(TableInfo table, String name) {
		return table.indexes().stream().filter(each -> each.name().equals(name)).findFirst().orElseThrow();
	}

	private static TableIndexes toResponse(Engine engine, TableInfo table, TableReaders readers, List<String> hidden) {
		Map<IndexInfo, IndexInfo> coveredBy = RedundantIndexFinder.find(table)
			.stream()
			.collect(Collectors.toMap(RedundantIndexFinder.Redundant::index, RedundantIndexFinder.Redundant::coveredBy));
		List<IndexRow> rows = table.indexes().stream().map(index -> {
			IndexInfo cover = coveredBy.get(index);
			return new IndexRow(index.name(), index.unique(), index.columns(), readers.using(index),
					cover == null ? null : cover.name(), cover == null ? null : cleanup(engine, table.name(), index.name()));
		}).toList();
		return new TableIndexes(table.name(), table.estimatedRows(), rows,
				hidden.stream().map(name -> new HiddenIndex(name, cleanup(engine, table.name(), name))).toList(),
				readers.of(table.name()), readers.scanning(table.name()),
				readers.missing(table)
					.entrySet()
					.stream()
					.map(entry -> new MissingIndex(entry.getKey().name(), entry.getKey().columns(), entry.getValue()))
					.toList());
	}

	private static Cleanup cleanup(Engine engine, String table, String index) {
		String alter = "ALTER TABLE `" + table + "` ";
		if (engine == Engine.POSTGRES) {
			return new Cleanup(null, null, engine.showDdl(alter + "DROP INDEX `" + index + "`"));
		}
		if (engine == Engine.SQLSERVER) {
			return new Cleanup(null, null, engine.showDdl(alter + "DROP INDEX `" + index + "`"));
		}
		return new Cleanup(engine.showDdl(alter + "ALTER INDEX `" + index + "` INVISIBLE"),
				engine.showDdl(alter + "ALTER INDEX `" + index + "` VISIBLE"),
				alter + "DROP INDEX `" + index + "`");
	}

	private TableReaders readers(long teamId) {
		List<MonitoredQuery> monitored = queries.findAll(teamId);
		List<Long> ids = monitored.stream().map(MonitoredQuery::getId).toList();
		Map<Long, Measurement> baselines = latest(Kind.BASELINE, ids);
		Map<Long, Measurement> currents = latest(Kind.CURRENT, ids);
		return new TableReaders(monitored.stream().map(query -> {
			Measurement baseline = baselines.get(query.getId());
			Measurement latest = Stream.of(baseline, currents.get(query.getId()))
				.filter(Objects::nonNull)
				.max(Comparator.comparing(Measurement::getId))
				.orElse(null);
			return new TableReaders.Reader(query.getName(), query.getExecutableSql(),
					SelectParser.parse(query.getExecutableSql()).tables(), baseline, latest);
		}).toList());
	}

	private Map<Long, Measurement> latest(Kind kind, List<Long> ids) {
		return measurements.findLatest(kind, ids)
			.stream()
			.collect(Collectors.toMap(Measurement::getQueryId, Function.identity(),
					BinaryOperator.maxBy(Comparator.comparing(Measurement::getId))));
	}

	record IndexUsage(String unavailable, Instant since, boolean recent, String caution, List<UnusedRow> unused,
			List<MergeRow> merges) {
	}

	record UnusedRow(String table, String name, List<String> columns, List<String> usedBy, Cleanup cleanup) {
	}

	/** @param unchecked 쓰는 감시 쿼리가 없어, 실측해도 그 인덱스를 쓰던 조회는 확인되지 않는 인덱스 */
	record MergeRow(String table, List<IndexAnalyzer.Used> indexes, List<String> columns, String createDdl, List<String> dropDdls,
			List<String> unchecked) {
	}

	/**
	 * @param queries 이 테이블이 나오는 감시 쿼리
	 * @param scannedBy 그 가운데 인덱스 없이 테이블 전체를 읽는 쿼리
	 * @param missing 기준을 잴 때 쓰였지만 지금은 없는 인덱스
	 */
	record TableIndexes(String table, long estimatedRows, List<IndexRow> indexes, List<HiddenIndex> hidden,
			List<String> queries, List<String> scannedBy, List<MissingIndex> missing) {
	}

	/** @param queries 이 인덱스를 쓰던 감시 쿼리 */
	record MissingIndex(String name, List<String> columns, List<String> queries) {
	}

	/** coveredBy와 cleanup은 중복일 때만 있다. */
	record IndexRow(String name, boolean unique, List<String> columns, List<String> usedBy, String coveredBy,
			Cleanup cleanup) {
	}

	record HiddenIndex(String name, Cleanup cleanup) {
	}

	/** 숨기기 → 확인 → 삭제 순서로 쓰는 문장. 이 도구가 실행하지는 않는다. PostgreSQL에는 숨기는 기능이 없어 지우는 문장만 있다. */
	record Cleanup(String hideDdl, String showDdl, String dropDdl) {
	}

}
