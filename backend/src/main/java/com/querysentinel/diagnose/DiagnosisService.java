package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticIssue;
import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.Engine;
import com.querysentinel.diagnose.Report.Basis;
import com.querysentinel.diagnose.Report.Kind;
import com.querysentinel.measure.SchemaReader;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.schema.IndexAnalyzer;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/** 연결된 DB나 올린 프로젝트에서 조회와 인덱스 문제를 찾는다. 찾은 쿼리는 실행하지 않는다. */
@Service
class DiagnosisService {

	private static final int MAX_TABLES = 500;

	private static final int MAX_FINDINGS = 200;

	private static final Pattern POSTGRES_SIGN = Pattern.compile(
			"\\b(BIGSERIAL|TIMESTAMPTZ|JSONB|BYTEA|plpgsql|pgvector|DISTINCT\\s+ON|TIMESTAMP\\s+WITH\\s+TIME\\s+ZONE|AS\\s+IDENTITY)\\b"
					+ "|org\\.postgresql|jdbc:postgresql|PostgreSQLDialect", Pattern.CASE_INSENSITIVE);

	private static final Pattern MYSQL_SIGN = Pattern.compile("\\bENGINE\\s*=\\s*\\w+|\\bAUTO_INCREMENT\\b|com\\.mysql|jdbc:mysql|MySQL\\w{0,40}Dialect",
			Pattern.CASE_INSENSITIVE);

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
		IndexAnalyzer.Analysis usage;
		try (Connection connection = database.target().open()) {
			schema = readSchema(connection, database.schema(), notes);
			usage = IndexAnalyzer.analyze(connection, database.schema(), schema.values());
			if (usage.unavailable() != null) {
				notes.add(usage.unavailable());
			}
			else if (!usage.unused().isEmpty()) {
				notes.add((usage.recent() ? "사용 통계를 모은 지 7일이 안 됐거나 시작 시점을 알 수 없어 '쓰인 기록이 없는 인덱스'는 틀릴 수 있습니다. " : "")
						+ IndexAnalyzer.CAUTION);
			}
			List<FoundQuery> digests = DigestReader.read(connection, database.schema());
			if (digests == null) {
				String off = database.engine() == Engine.MARIADB
						? "MariaDB는 performance_schema=ON으로 서버를 띄워야 실행 통계가 쌓입니다. " : "";
				notes.add(database.engine().isIndexOnly() ? database.engine().label() + "의 실행 통계는 아직 읽지 않아 감시 쿼리와 스키마만 분석했습니다."
						: database.engine() == Engine.POSTGRES
						? "pg_stat_statements를 읽을 수 없어 감시 쿼리와 스키마만 분석했습니다. DB 관리자가 shared_preload_libraries에 pg_stat_statements를 넣고 "
								+ "CREATE EXTENSION pg_stat_statements와 GRANT pg_read_all_stats를 실행하면 실제로 실행된 쿼리까지 분석합니다."
						: off + "실행 통계를 읽을 수 없어 감시 쿼리와 스키마만 분석했습니다. DB 관리자가 대상 계정에 "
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
			found.add(new FoundQuery(database.engine().write(query.getSqlText()), "감시 쿼리: " + query.getName(), 0, false, null));
		}
		return report(Kind.DATABASE, Basis.DATABASE, 0, schema, found, 0, List.of(), SchemaFindings.unused(usage.unused(), database.engine()), notes,
				database.engine());
	}

	Report project(long teamId, String name, InputStream upload) throws IOException, SQLException {
		if (!reading.tryAcquire()) {
			throw ApiException.conflict("다른 프로젝트를 분석하는 중입니다. 잠시 뒤 다시 올리세요.");
		}
		try {
			List<SourceFile> files = ProjectReader.read(name, upload);
			JpaModel model = new JpaModel(files);
			ProjectQueries project = new ProjectQueries(files, model);
			// 파일만으로는 MariaDB를 MySQL과 가릴 수 없어, 연결한 DB를 따른다
			Engine engine = engineOf(files) == Engine.MYSQL && databases.engine(teamId) == Engine.MARIADB ? Engine.MARIADB
					: engineOf(files);
			Map<String, TableInfo> declared = declaredSchema(files, model, engine);
			List<String> notes = new ArrayList<>();
			List<FoundQuery> found = new ArrayList<>(UploadedStats.queries(files, engine, notes));
			found.addAll(project.found());
			if (found.isEmpty() && declared.isEmpty()) {
				throw ApiException.badRequest("조회 쿼리나 테이블 정의를 찾지 못했습니다. 소스 코드, 매퍼 XML, 엔티티, DDL이 들어 있는지 확인하세요.");
			}
			if (engine == Engine.POSTGRES) {
				notes.add("PostgreSQL을 쓰는 프로젝트로 보고 분석했습니다. GIN 같은 btree가 아닌 인덱스는 분석하지 않습니다.");
			}
			Map<String, TableInfo> connected = connectedSchema(teamId, declared, found, notes, engine);
			if (files.stream().anyMatch(file -> file.hasExtension("xml") && file.text().contains("<if "))) {
				notes.add("MyBatis의 동적 조건은 모두 들어간다고 가정했습니다. 일부 조건만 쓰는 화면은 결과가 다를 수 있습니다.");
			}
			if (connected == null) {
				declared = UploadedStats.withRowCounts(files, declared, notes);
			}
			return report(Kind.PROJECT, connected == null ? Basis.PROJECT : Basis.DATABASE, files.size(),
					connected == null ? declared : connected, found, project.unsupported(), LoopCallScanner.scan(files), List.of(), notes, engine);
		}
		finally {
			reading.release();
		}
	}

	/** 파일마다 어느 DB에만 있는 표현이 나오는지 세어 많은 쪽으로 본다. 같으면 MySQL */
	static Engine engineOf(List<SourceFile> files) {
		long postgres = files.stream().filter(file -> POSTGRES_SIGN.matcher(file.text()).find()).count();
		long mysql = files.stream().filter(file -> MYSQL_SIGN.matcher(file.text()).find()).count();
		return postgres > mysql ? Engine.POSTGRES : Engine.MYSQL;
	}

	private static Map<String, TableInfo> declaredSchema(List<SourceFile> files, JpaModel model, Engine engine) {
		SchemaScript script = new SchemaScript(engine);
		files.stream()
			.filter(file -> file.hasExtension("sql"))
			.flatMap(file -> SqlScript.split(file.text()).stream())
			.forEach(statement -> script.apply(statement.sql()));
		Map<String, TableInfo> declared = new LinkedHashMap<>();
		// PostgreSQL은 외래 키에 인덱스를 만들지 않으므로 엔티티의 관계에서 짐작한 인덱스를 뺀다
		model.tables().forEach((name, table) -> declared.put(name, engine.isMysql() ? table
				: new TableInfo(name, table.estimatedRows(), table.columns(),
						table.indexes().stream().filter(index -> index.unique() || !index.name().startsWith("fk_")).toList(), Map.of(), false)));
		// 실제로 적용되는 것은 DDL이므로 엔티티보다 우선한다
		declared.putAll(script.tables());
		return declared;
	}

	/** 프로젝트가 쓰는 테이블의 절반 이상이 연결된 DB에 있으면 그 스키마를 쓴다. 아니면 null */
	private Map<String, TableInfo> connectedSchema(long teamId, Map<String, TableInfo> declared, List<FoundQuery> found,
			List<String> notes, Engine engine) throws SQLException {
		if (databases.isConnected(teamId) && databases.engine(teamId) == engine) {
			TeamDatabase database = databases.of(teamId);
			try (Connection connection = database.target().open()) {
				List<String> dbNotes = new ArrayList<>();
				Map<String, TableInfo> schema = readSchema(connection, database.schema(), dbNotes);
				List<String> used = Stream.concat(declared.keySet().stream(), FindingCollector.tables(found, engine).stream())
					.distinct()
					.toList();
				if (used.stream().filter(schema::containsKey).count() * 2 > used.size()) {
					notes.addAll(dbNotes);
					schema.keySet().retainAll(used);
					return schema;
				}
			}
			catch (DatabaseUnavailableException e) {
				notes.add("연결된 DB에 접속할 수 없어 프로젝트 안의 테이블 정의만 사용했습니다.");
			}
		}
		notes.add(declared.isEmpty() ? "테이블 정의를 찾지 못해 인덱스는 판단하지 않았습니다. DDL이나 엔티티를 함께 넣거나, 스키마 덤프(.sql)를 zip에 담아 올리세요."
				: "프로젝트 안의 테이블 정의를 기준으로 분석했습니다.");
		return null;
	}

	/** 이름은 쿼리에서 찾을 때와 같게 소문자로 맞춘다. */
	private Map<String, TableInfo> readSchema(Connection connection, String schema, List<String> notes) throws SQLException {
		List<String> names = schemaReader.tableNames(connection, schema);
		if (names.size() > MAX_TABLES) {
			notes.add(String.format(Locale.ROOT, "테이블이 %,d개라 이름순으로 %d개만 분석했습니다.", names.size(), MAX_TABLES));
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		schemaReader.read(connection, schema, names.stream().limit(MAX_TABLES).toList())
			.forEach((name, table) -> tables.put(name.toLowerCase(Locale.ROOT), table));
		return tables;
	}

	private static Report report(Kind kind, Basis basis, int files, Map<String, TableInfo> schema, List<FoundQuery> found,
			int skipped, List<FoundQuery> loops, List<Finding> unused, List<String> notes, Engine engine) {
		FindingCollector collector = new FindingCollector(schema, engine);
		found.forEach(collector::review);
		StaticIssue inLoop = new StaticIssue(Severity.MEDIUM, "QUERY_IN_LOOP", "반복문 안에서 한 건씩 조회합니다", null,
				"반복하는 횟수만큼 DB를 오갑니다. 쿼리 하나는 빨라도 100번이면 100배 걸립니다(N+1).",
				"필요한 값을 먼저 모아 IN 조건 한 번으로 조회한 뒤 Map으로 찾아 쓰거나, 조인으로 함께 가져옵니다.", List.of(), null);
		loops.forEach(call -> collector.add(inLoop, call));
		List<Finding> findings = Stream.of(collector.findings(), schemaFindings(schema, collector, engine), unused)
			.flatMap(List::stream)
			.sorted(FindingCollector.RANK)
			.toList();
		if (findings.size() > MAX_FINDINGS) {
			notes.add(String.format(Locale.ROOT, "문제가 %,d건이라 순위가 높은 %d건만 남겼습니다.", findings.size(), MAX_FINDINGS));
		}
		return new Report(kind, basis, files, schema.size(), collector.queries(), collector.unsupported() + skipped,
				findings.stream().limit(MAX_FINDINGS).toList(), notes);
	}

	/** 쿼리에서 이미 같은 인덱스를 권했으면 스키마만 보고 다시 권하지 않는다. */
	private static List<Finding> schemaFindings(Map<String, TableInfo> schema, FindingCollector collector, Engine engine) {
		List<String> ddl = collector.findings().stream().map(Finding::ddl).filter(Objects::nonNull).toList();
		return SchemaFindings.find(schema, engine)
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
