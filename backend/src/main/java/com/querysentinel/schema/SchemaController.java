package com.querysentinel.schema;

import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SchemaController {

	private final SqlDatabase targetDatabase;

	private final SchemaReader schemaReader;

	private final QueryService queries;

	private final MeasurementRepository measurements;

	private final String targetSchema;

	SchemaController(SqlDatabase targetDatabase, SchemaReader schemaReader, QueryService queries,
			MeasurementRepository measurements, QsProperties properties) {
		this.targetDatabase = targetDatabase;
		this.schemaReader = schemaReader;
		this.queries = queries;
		this.measurements = measurements;
		this.targetSchema = properties.target().schema();
	}

	@GetMapping("/api/schema/indexes")
	List<TableIndexes> indexes() throws SQLException {
		List<MonitoredQuery> monitored = queries.findAll();
		try (Connection connection = targetDatabase.open()) {
			return schemaReader.read(connection, targetSchema, schemaReader.tableNames(connection, targetSchema))
				.values()
				.stream()
				.map(table -> {
					var redundant = RedundantIndexFinder.find(table);
					return new TableIndexes(table.name(), table.estimatedRows(), table.indexes().stream().map(index -> {
						IndexInfo coveredBy = redundant.stream()
							.filter(each -> each.index() == index)
							.map(RedundantIndexFinder.Redundant::coveredBy)
							.findFirst()
							.orElse(null);
						return new IndexRow(index.name(), index.unique(), index.columns(), usedBy(monitored, index),
								coveredBy == null ? null : coveredBy.name(),
								coveredBy == null ? null : "ALTER TABLE `" + table.name() + "` DROP INDEX `" + index.name() + "`");
					}).toList());
				})
				.toList();
		}
	}

	/** 가장 최근 측정의 실행 계획에서 이 인덱스를 쓴 감시 쿼리. 인덱스 이름은 다른 테이블과 겹칠 수 있다. */
	private List<String> usedBy(List<MonitoredQuery> monitored, IndexInfo index) {
		return monitored.stream()
			.filter(query -> Stream.of(Kind.CURRENT, Kind.BASELINE)
				.map(kind -> measurements.findFirstByQueryIdAndKindOrderByIdDesc(query.getId(), kind).orElse(null))
				.filter(measurement -> measurement != null)
				.max((a, b) -> Long.compare(a.getId(), b.getId()))
				.filter(measurement -> uses(measurement, index))
				.isPresent())
			.map(MonitoredQuery::getName)
			.toList();
	}

	private static boolean uses(Measurement measurement, IndexInfo index) {
		return measurement.getIndexes().contains(index)
				&& measurement.getPlan().stream().anyMatch(row -> index.name().equals(row.key()));
	}

	record TableIndexes(String table, long estimatedRows, List<IndexRow> indexes) {
	}

	/** coveredBy와 dropDdl은 중복일 때만 있다. 이 도구가 실행하지는 않는다. */
	record IndexRow(String name, boolean unique, List<String> columns, List<String> usedBy, String coveredBy,
			String dropDdl) {
	}

}
