package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticIssue;
import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.advisor.StaticReview;
import com.querysentinel.common.Engine;
import com.querysentinel.diagnose.Finding.Place;
import com.querysentinel.diagnose.FoundQuery.Stats;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.common.InvalidSqlException;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 쿼리마다 찾은 문제를 해결 방법이 같은 것끼리 묶는다. 인덱스 하나로 쿼리 여럿이 풀리면 한 번만 보여준다. */
final class FindingCollector {

	private static final int MAX_PLACES = 20;

	/** 조건은 맞는데도 이만큼 읽고 이 배수로 버리면 구문으로는 알 수 없는 문제가 있다 */
	private static final long HEAVY_ROWS = 10_000;

	private static final long HEAVY_RATIO = 100;

	private record Each(StaticIssue issue, FoundQuery query) {
	}

	private final Map<String, TableInfo> schema;

	private final Map<String, List<Each>> groups = new LinkedHashMap<>();

	/** 같은 SQL은 한 번만 해석한다. 읽을 수 없는 SQL이면 비어 있다 */
	private final Map<String, Optional<List<StaticIssue>>> reviewed = new HashMap<>();

	private int queries;

	private int unsupported;

	private final Engine engine;

	FindingCollector(Map<String, TableInfo> schema, Engine engine) {
		this.engine = engine;
		this.schema = schema;
	}

	int queries() {
		return queries;
	}

	int unsupported() {
		return unsupported;
	}

	void review(FoundQuery query) {
		Optional<List<StaticIssue>> read = reviewed.computeIfAbsent(query.sql(), sql -> issues(query));
		if (read.isEmpty()) {
			unsupported++;
			return;
		}
		List<StaticIssue> issues = read.get();
		queries++;
		for (StaticIssue issue : issues) {
			// 메서드 이름으로 만든 쿼리의 SELECT *는 작성자가 고를 수 있는 것이 아니다
			if (!query.generated() || !issue.code().equals("SELECT_LARGE_COLUMNS")) {
				add(issue, query);
			}
		}
		Stats stats = query.stats();
		if (issues.isEmpty() && stats != null && stats.avgRowsExamined() >= HEAVY_ROWS
				&& stats.avgRowsExamined() >= HEAVY_RATIO * Math.max(stats.avgRowsSent(), 1)) {
			add(new StaticIssue(Severity.MEDIUM, "HEAVY_READ", "읽은 행에 비해 돌려주는 행이 적습니다", null,
					"구문과 인덱스만 봐서는 원인을 알 수 없지만, 실행할 때마다 많은 행을 읽고 대부분 버립니다.",
					"실제 파라미터 값으로 감시 쿼리에 등록하면 실행계획을 분석해 수정안을 찾습니다.", List.of(), null), query);
		}
	}

	private Optional<List<StaticIssue>> issues(FoundQuery query) {
		try {
			return Optional.of(StaticReview.review(query.readable(engine), schema, engine));
		}
		// 해석은 됐어도 규칙이 트리를 따라가다 스택을 넘길 수 있다. 문장 하나 때문에 진단 전체를 버리지 않는다
		catch (InvalidSqlException | StackOverflowError e) {
			return Optional.empty();
		}
	}

	void add(StaticIssue issue, FoundQuery query) {
		String key = issue.indexColumns().isEmpty()
				? String.join("|", issue.code(), String.valueOf(issue.table()), issue.reason(), String.valueOf(issue.rewrittenSql()),
						issue.code().equals("HEAVY_READ") ? query.sql() : "")
				: "INDEX|" + issue.table() + "|" + String.join(",", issue.indexColumns());
		groups.computeIfAbsent(key, each -> new ArrayList<>()).add(new Each(issue, query));
	}

	/**
	 * 심각·주의를 먼저, 참고를 뒤에 둔다. 각 묶음 안에서는 실행 통계의 시간에 심각도 가중치를 곱한 값이 큰 것부터이고,
	 * 통계가 없으면 0이라 심각도, 여러 곳에 있는 순서가 된다. 통계 없는 심각 문제가 오래 걸리는 참고 아래로 묻히지 않는다.
	 */
	static final Comparator<Finding> RANK = Comparator.comparing((Finding finding) -> finding.severity() == Severity.LOW)
		.thenComparing(finding -> totalMs(finding) * weight(finding.severity()), Comparator.reverseOrder())
		.thenComparing(Finding::severity)
		.thenComparing(Comparator.comparingInt(Finding::placeCount).reversed());

	private static int weight(Severity severity) {
		return switch (severity) {
			case HIGH -> 10;
			case MEDIUM -> 3;
			case LOW -> 1;
		};
	}

	/** 순위가 높은 것부터 */
	List<Finding> findings() {
		foldIndexes();
		return groups.values()
			.stream()
			.map(this::toFinding)
			.sorted(RANK)
			.toList();
	}

	/** (a) 인덱스가 필요한 쿼리는 (a, b) 인덱스로도 풀린다. */
	private void foldIndexes() {
		List<String> keys = groups.keySet().stream().filter(key -> key.startsWith("INDEX|")).toList();
		for (String key : keys) {
			keys.stream()
				.filter(longer -> longer.startsWith(key + ",") && groups.containsKey(longer))
				.findFirst()
				.ifPresent(longer -> groups.get(longer).addAll(groups.remove(key)));
		}
	}

	private Finding toFinding(List<Each> group) {
		StaticIssue lead = group.stream().map(Each::issue).min(Comparator.comparing(StaticIssue::severity)).orElseThrow();
		List<String> columns = group.getFirst().issue().indexColumns();
		String ddl = columns.isEmpty() ? null : StaticReview.createIndex(schema.get(lead.table()), columns);
		if (ddl != null && engine == Engine.POSTGRES) {
			for (Each each : group) {
				ddl = ddl.endsWith("_ops)") ? ddl : StaticReview.forPostgresLike(ddl, each.query().sql(), schema.get(lead.table()));
			}
		}
		Collection<Place> places = group.stream()
			.map(Each::query)
			.sorted(Comparator.comparingDouble((FoundQuery query) -> query.stats() == null ? 0 : query.stats().totalMs()).reversed())
			.map(query -> new Place(query.source(), query.line(), query.generated() ? engine.write(query.sql()) : query.sql(), query.stats()))
			.collect(Collectors.toCollection(LinkedHashSet::new));
		Severity severity = lead.severity();
		String reason = lead.reason();
		if (severity == Severity.HIGH && group.stream().allMatch(each -> each.query().stats() == null) && maySmall(schema.get(lead.table()))) {
			severity = Severity.MEDIUM;
			reason += " 행 수를 모르고 시각 컬럼이 없어 계속 쌓이는 테이블인지 알 수 없으므로 주의로 낮췄습니다.";
		}
		return new Finding(severity, lead.code(), lead.title(), lead.table(), rows(lead.table()), reason, lead.fix(), engine.showDdl(ddl), engine.write(lead.rewrittenSql()),
				places.stream().limit(MAX_PLACES).toList(), places.size());
	}

	/**
	 * 행 수를 모르는 테이블 가운데 날짜·시각 컬럼이 없는 것. 코드표처럼 늘 작을 수 있다.
	 * 시각 컬럼이 있으면 주문·이력처럼 행이 계속 쌓인다고 보고 심각을 유지한다.
	 */
	private static boolean maySmall(TableInfo table) {
		return table != null && table.estimatedRows() == StaticReview.UNKNOWN_ROWS && !table.columns().isEmpty()
				&& table.columns()
					.entrySet()
					.stream()
					.noneMatch(column -> column.getKey().endsWith("_at") || column.getValue().startsWith("date")
							|| column.getValue().startsWith("timestamp"));
	}

	private Long rows(String table) {
		TableInfo info = schema.get(table);
		return info == null || info.estimatedRows() == StaticReview.UNKNOWN_ROWS ? null : info.estimatedRows();
	}

	private static double totalMs(Finding finding) {
		return finding.places().stream().map(Place::stats).filter(Objects::nonNull).mapToDouble(Stats::totalMs).sum();
	}

	/** 읽을 수 있는 쿼리들이 쓰는 테이블 */
	static List<String> tables(List<FoundQuery> queries, Engine engine) {
		return queries.stream().flatMap(query -> {
			try {
				return SelectParser.parse(query.readable(engine)).tables().stream();
			}
			catch (InvalidSqlException e) {
				return Stream.empty();
			}
		}).distinct().toList();
	}

}
