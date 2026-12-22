package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticIssue;
import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.diagnose.Report.Basis;
import com.querysentinel.diagnose.Report.Kind;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/** 연결된 DB나 올린 프로젝트에서 조회와 인덱스 문제를 찾는다. 찾은 쿼리는 실행하지 않는다. */
@Service
class DiagnosisService {

	private static final int MAX_TABLES = 500;

	private static final int MAX_FINDINGS = 200;

	private final TeamDatabases databases;

	private final SchemaReader schemaReader;

	private final QueryService queries;

	/** 큰 프로젝트를 여럿 함께 읽으면 메모리와 CPU를 많이 쓰므로 하나씩 읽는다. */
	private final Semaphore reading = new Semaphore(1);

	DiagnosisService(TeamDatabases databases, SchemaReader schemaReader, QueryService queries) {
		this.databases = databases;
		this.schemaReader = schemaReader;
		this.queries = queries;
	}

	Report database(long teamId) throws SQLException {
		TeamDatabase database = databases.of(teamId);
		List<String> notes = new ArrayList<>();
		List<FoundQuery> found = new ArrayList<>();
		Map<String, TableInfo> schema;
		try (Connection connection = database.target().open()) {
			schema = readSchema(connection, database.schema(), notes);
			List<FoundQuery> digests = DigestReader.read(connection, database.schema());
			if (digests == null) {
				notes.add("실행 통계를 읽을 권한이 없어 감시 쿼리와 스키마만 봤습니다. DB 관리자가 대상 계정에 "
						+ "GRANT SELECT ON performance_schema.events_statements_summary_by_digest를 주면 실제로 실행된 쿼리까지 분석합니다.");
			}
			else if (digests.isEmpty()) {
				notes.add("DB에 남은 실행 통계가 없습니다. 서버를 다시 시작했거나 아직 쿼리가 실행되지 않았습니다.");
			}
			else {
				found.addAll(digests);
			}
		}
		for (MonitoredQuery query : queries.findAll(teamId)) {
			found.add(new FoundQuery(query.getSqlText(), "감시 쿼리: " + query.getName(), 0, false, null));
		}
		return report(Kind.DATABASE, Basis.DATABASE, 0, schema, found, 0, List.of(), notes);
	}

	Report project(long teamId, String name, InputStream upload) throws IOException, SQLException {
		if (!reading.tryAcquire()) {
			throw ApiException.conflict("다른 프로젝트를 분석하는 중입니다. 잠시 뒤 다시 올리세요.");
		}
		try {
			List<SourceFile> files = ProjectReader.read(name, upload);
			JpaModel model = new JpaModel(files);
			ProjectQueries project = new ProjectQueries(files, model);
			Map<String, TableInfo> declared = declaredSchema(files, model);
			if (project.found().isEmpty() && declared.isEmpty()) {
				throw ApiException.badRequest("조회 쿼리나 테이블 정의를 찾지 못했습니다. 소스 코드, 매퍼 XML, 엔티티, DDL이 들어 있는지 확인하세요.");
			}
			List<String> notes = new ArrayList<>();
			Map<String, TableInfo> connected = connectedSchema(teamId, declared, project.found(), notes);
			if (files.stream().anyMatch(file -> file.hasExtension("xml") && file.text().contains("<if "))) {
				notes.add("MyBatis의 동적 조건은 모두 들어간 경우로 봤습니다. 일부 조건만 쓰는 화면은 결과가 다를 수 있습니다.");
			}
			return report(Kind.PROJECT, connected == null ? Basis.PROJECT : Basis.DATABASE, files.size(),
					connected == null ? declared : connected, project.found(), project.unsupported(), LoopCallScanner.scan(files), notes);
		}
		finally {
			reading.release();
		}
	}

	private static Map<String, TableInfo> declaredSchema(List<SourceFile> files, JpaModel model) {
		SchemaScript script = new SchemaScript();
		files.stream()
			.filter(file -> file.hasExtension("sql"))
			.flatMap(file -> SqlScript.split(file.text()).stream())
			.forEach(statement -> script.apply(statement.sql()));
		Map<String, TableInfo> declared = new LinkedHashMap<>(model.tables());
		// 실제로 적용되는 것은 DDL이므로 엔티티보다 우선한다
		declared.putAll(script.tables());
		return declared;
	}

	/** 프로젝트가 쓰는 테이블의 절반 이상이 연결된 DB에 있으면 그 스키마를 쓴다. 아니면 null */
	private Map<String, TableInfo> connectedSchema(long teamId, Map<String, TableInfo> declared, List<FoundQuery> found,
			List<String> notes) throws SQLException {
		if (databases.isConnected(teamId)) {
			TeamDatabase database = databases.of(teamId);
			try (Connection connection = database.target().open()) {
				List<String> dbNotes = new ArrayList<>();
				Map<String, TableInfo> schema = readSchema(connection, database.schema(), dbNotes);
				List<String> used = Stream.concat(declared.keySet().stream(), FindingCollector.tables(found).stream())
					.distinct()
					.toList();
				if (used.stream().filter(schema::containsKey).count() * 2 > used.size()) {
					notes.addAll(dbNotes);
					schema.keySet().retainAll(used);
					return schema;
				}
			}
			catch (DatabaseUnavailableException e) {
				notes.add("연결된 DB에 접속할 수 없어 프로젝트 안의 테이블 정의만 봤습니다.");
			}
		}
		notes.add(declared.isEmpty() ? "테이블 정의를 찾지 못해 인덱스는 판단하지 않았습니다. DDL이나 엔티티를 함께 넣거나, 스키마 덤프(.sql)를 zip에 담아 올리세요."
				: "프로젝트 안의 테이블 정의를 기준으로 봤습니다. 행 수를 모르므로 작은 테이블의 문제도 심각하게 표시될 수 있습니다.");
		return null;
	}

	/** 이름은 쿼리에서 찾을 때와 같게 소문자로 맞춘다. */
	private Map<String, TableInfo> readSchema(Connection connection, String schema, List<String> notes) throws SQLException {
		List<String> names = schemaReader.tableNames(connection, schema);
		if (names.size() > MAX_TABLES) {
			notes.add(String.format(Locale.ROOT, "테이블이 %,d개라 이름순으로 %d개만 봤습니다.", names.size(), MAX_TABLES));
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		schemaReader.read(connection, schema, names.stream().limit(MAX_TABLES).toList())
			.forEach((name, table) -> tables.put(name.toLowerCase(Locale.ROOT), table));
		return tables;
	}

	private static Report report(Kind kind, Basis basis, int files, Map<String, TableInfo> schema, List<FoundQuery> found,
			int skipped, List<FoundQuery> loops, List<String> notes) {
		FindingCollector collector = new FindingCollector(schema);
		found.forEach(collector::review);
		StaticIssue inLoop = new StaticIssue(Severity.MEDIUM, "QUERY_IN_LOOP", "반복문 안에서 한 건씩 조회합니다", null,
				"반복하는 횟수만큼 DB를 오갑니다. 쿼리 하나는 빨라도 100번이면 100배 걸립니다(N+1).",
				"필요한 값을 먼저 모아 IN 조건 한 번으로 조회한 뒤 Map으로 찾아 쓰거나, 조인으로 함께 가져옵니다.", List.of(), null);
		loops.forEach(call -> collector.add(inLoop, call));
		List<Finding> findings = Stream.concat(collector.findings().stream(), schemaFindings(schema, collector).stream())
			.sorted(Comparator.comparing(Finding::severity))
			.toList();
		if (findings.size() > MAX_FINDINGS) {
			notes.add(String.format(Locale.ROOT, "문제가 %,d건이라 심한 순서로 %d건만 남겼습니다.", findings.size(), MAX_FINDINGS));
		}
		return new Report(kind, basis, files, schema.size(), collector.queries(), collector.unsupported() + skipped,
				findings.stream().limit(MAX_FINDINGS).toList(), notes);
	}

	/** 쿼리에서 이미 같은 인덱스를 권했으면 스키마만 보고 다시 권하지 않는다. */
	private static List<Finding> schemaFindings(Map<String, TableInfo> schema, FindingCollector collector) {
		List<String> ddl = collector.findings().stream().map(Finding::ddl).filter(Objects::nonNull).toList();
		return SchemaFindings.find(schema)
			.stream()
			.filter(finding -> !finding.code().equals("REFERENCE_WITHOUT_INDEX")
					|| ddl.stream().noneMatch(other -> samePrefix(other, finding.ddl())))
			.toList();
	}

	/** {@code ... ON `orders` (`user_id`)}와 {@code ... ON `orders` (`user_id`, `created_at`)} */
	private static boolean samePrefix(String longer, String shorter) {
		String target = shorter.substring(shorter.indexOf(" ON "), shorter.length() - 1);
		return longer.contains(target + ",") || longer.contains(target + ")");
	}

}
