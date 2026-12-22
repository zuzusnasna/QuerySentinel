package com.querysentinel.schema;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
		Map<String, Measurement> latest = latestByQueryName(teamId);
		TeamDatabase database = databases.of(teamId);
		try (Connection connection = database.target().open()) {
			Map<String, List<String>> hidden = schemaReader.hiddenIndexes(connection, database.schema());
			return schemaReader.read(connection, database.schema(), schemaReader.tableNames(connection, database.schema()))
				.values()
				.stream()
				.map(table -> toResponse(table, latest, hidden.getOrDefault(table.name(), List.of())))
				.toList();
		}
	}

	private static TableIndexes toResponse(TableInfo table, Map<String, Measurement> latest, List<String> hidden) {
		Map<IndexInfo, IndexInfo> coveredBy = RedundantIndexFinder.find(table)
			.stream()
			.collect(Collectors.toMap(RedundantIndexFinder.Redundant::index, RedundantIndexFinder.Redundant::coveredBy));
		List<IndexRow> rows = table.indexes().stream().map(index -> {
			IndexInfo cover = coveredBy.get(index);
			return new IndexRow(index.name(), index.unique(), index.columns(), usedBy(latest, index),
					cover == null ? null : cover.name(), cover == null ? null : cleanup(table.name(), index.name()));
		}).toList();
		return new TableIndexes(table.name(), table.estimatedRows(), rows,
				hidden.stream().map(name -> new HiddenIndex(name, cleanup(table.name(), name))).toList());
	}

	private static Cleanup cleanup(String table, String index) {
		String alter = "ALTER TABLE `" + table + "` ";
		return new Cleanup(alter + "ALTER INDEX `" + index + "` INVISIBLE", alter + "ALTER INDEX `" + index + "` VISIBLE",
				alter + "DROP INDEX `" + index + "`");
	}

	/** 감시 쿼리 이름 → 기준과 현재 가운데 더 최근 측정 */
	private Map<String, Measurement> latestByQueryName(long teamId) {
		List<MonitoredQuery> monitored = queries.findAll(teamId);
		List<Long> ids = monitored.stream().map(MonitoredQuery::getId).toList();
		Map<Long, Measurement> byId = Stream.of(Kind.BASELINE, Kind.CURRENT)
			.flatMap(kind -> measurements.findLatest(kind, ids).stream())
			.collect(Collectors.toMap(Measurement::getQueryId, Function.identity(),
					BinaryOperator.maxBy(Comparator.comparing(Measurement::getId))));
		Map<String, Measurement> byName = new LinkedHashMap<>();
		monitored.stream()
			.filter(query -> byId.containsKey(query.getId()))
			.forEach(query -> byName.put(query.getName(), byId.get(query.getId())));
		return byName;
	}

	/** 인덱스 이름은 다른 테이블과 겹칠 수 있어, 그 측정이 본 인덱스인지도 확인한다. */
	private static List<String> usedBy(Map<String, Measurement> latest, IndexInfo index) {
		return latest.entrySet()
			.stream()
			.filter(entry -> entry.getValue().getIndexes().contains(index)
					&& entry.getValue().getPlan().stream().anyMatch(row -> index.name().equals(row.key())))
			.map(Map.Entry::getKey)
			.toList();
	}

	record TableIndexes(String table, long estimatedRows, List<IndexRow> indexes, List<HiddenIndex> hidden) {
	}

	/** coveredBy와 cleanup은 중복일 때만 있다. */
	record IndexRow(String name, boolean unique, List<String> columns, List<String> usedBy, String coveredBy,
			Cleanup cleanup) {
	}

	record HiddenIndex(String name, Cleanup cleanup) {
	}

	/** 숨기기 → 확인 → 삭제 순서로 쓰는 문장. 이 도구가 실행하지는 않는다. */
	record Cleanup(String hideDdl, String showDdl, String dropDdl) {
	}

}
