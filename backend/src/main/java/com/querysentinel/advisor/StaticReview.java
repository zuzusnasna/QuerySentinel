package com.querysentinel.advisor;

import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/**
 * 파라미터 값을 몰라 실행할 수 없는 쿼리를 구문과 스키마만으로 검토한다. 효과는 추정이므로,
 * 확인하려면 쿼리를 등록해 측정하고 샌드박스에서 검증해야 한다.
 */
public final class StaticReview {

	/** 행 수를 모르는 스키마(DDL 파일, 엔티티)의 {@link TableInfo#estimatedRows()} */
	public static final long UNKNOWN_ROWS = -1;

	private static final long SMALL_ROWS = 1_000;

	private static final long MEDIUM_ROWS = 10_000;

	private static final Set<String> LARGE_TYPES = Set.of("text", "mediumtext", "longtext", "blob", "mediumblob",
			"longblob", "json");

	private static final Set<String> FLAG_TYPES = Set.of("bit", "tinyint");

	private final Map<String, TableInfo> schema;

	private final List<StaticIssue> issues = new ArrayList<>();

	private StaticReview(Map<String, TableInfo> schema) {
		this.schema = schema;
	}

	/** @param sql {@code ?}가 남아 있어도 된다. 읽을 수 없으면 InvalidSqlException */
	public static List<StaticIssue> review(String sql, Map<String, TableInfo> schema) {
		SelectParser.Parsed parsed = SelectParser.parse(sql);
		StaticReview review = new StaticReview(schema);
		review.conditions(parsed);
		review.indexes(parsed.select());
		return review.issues;
	}

	public static String createIndex(TableInfo table, List<String> columns) {
		return IndexDdl.create(table, columns);
	}

	private void conditions(SelectParser.Parsed parsed) {
		ConditionScan scan = ConditionScan.of(parsed.select());
		String table = parsed.tables().size() == 1 ? parsed.tables().iterator().next() : null;
		Severity bySize = bySize(Severity.HIGH, parsed.tables().stream().map(schema::get).toList());
		if (!scan.wrapped.isEmpty()) {
			// 바꿔 쓸 수 있는지는 구문 트리를 직접 고쳐 보고 정한다. 트리가 바뀌므로 새로 해석한 것을 쓴다
			String rewritten = rewrite(parsed.sql());
			issues.add(new StaticIssue(bySize, "FUNCTION_ON_COLUMN", "컬럼을 가공해 비교해서 인덱스를 못 씁니다", table,
					"`" + String.join("`, `", scan.wrapped) + "`는 행마다 값을 계산해야 비교할 수 있어, 컬럼에 인덱스가 있어도 전체를 읽습니다.",
					"컬럼은 그대로 두고 비교하는 값을 바꿉니다. 예: `DATE(created_at) = ?`는 `created_at >= 시작 AND created_at < 다음 날`로 씁니다.",
					List.of(), rewritten));
		}
		else {
			String rewritten = rewrite(parsed.sql());
			if (rewritten != null) {
				issues.add(new StaticIssue(bySize, "IMPLICIT_CONVERSION", "문자열 컬럼을 숫자와 비교합니다", table,
						"MySQL이 컬럼 값을 행마다 숫자로 바꿔 비교하므로 인덱스를 쓰지 못합니다.", "비교하는 값을 문자열로 넘깁니다.", List.of(),
						rewritten));
			}
		}
		if (!scan.wildcards.isEmpty()) {
			issues.add(new StaticIssue(bySize(Severity.MEDIUM, parsed.tables().stream().map(schema::get).toList()),
					"LEADING_WILDCARD", "앞에 %가 붙은 LIKE는 인덱스를 못 씁니다", table,
					"`" + String.join("`, `", scan.wildcards) + "`는 어떤 글자로 시작하는지 알 수 없어 모든 값을 확인합니다.",
					"앞부분이 일치하는 검색이면 `LIKE '검색어%'`로 바꿉니다. 중간 검색이 꼭 필요하면 FULLTEXT 인덱스(한국어는 ngram 파서)나 검색 엔진을 씁니다.",
					List.of(), null));
		}
		if (scan.random) {
			issues.add(new StaticIssue(bySize, "ORDER_BY_RAND", "무작위 정렬이 모든 행을 정렬합니다", table,
					"ORDER BY RAND()는 몇 행만 필요해도 모든 행에 난수를 붙여 정렬합니다.",
					"애플리케이션에서 기본 키 범위 안의 난수를 정한 뒤 `WHERE id >= ? ORDER BY id LIMIT 1`로 찾습니다.", List.of(), null));
		}
		if (scan.offset >= RewriteRule.DEEP_OFFSET) {
			issues.add(new StaticIssue(Severity.MEDIUM, "DEEP_OFFSET", "뒤쪽 페이지일수록 느려집니다", table,
					String.format(Locale.ROOT, "OFFSET %,d만큼의 행을 읽고 버립니다.", scan.offset),
					"마지막으로 본 값을 기억해 `WHERE id < ? ORDER BY id DESC LIMIT n`으로 이어 읽습니다. 쪽 번호가 필요하면 기본 키만 먼저 건너뛰는 지연 조인을 씁니다.",
					List.of(), null));
		}
		else if (scan.variableOffset) {
			issues.add(new StaticIssue(Severity.LOW, "VARIABLE_OFFSET", "뒤쪽 페이지에서 느려질 수 있습니다", table,
					"OFFSET이 커질수록 읽고 버리는 행이 늘어납니다.", "끝까지 넘겨 보는 화면이면 마지막으로 본 값부터 이어 읽는 방식을 씁니다. 앞쪽 몇 쪽만 본다면 그대로 둬도 됩니다.",
					List.of(), null));
		}
		if (scan.repeatedSubquery) {
			issues.add(new StaticIssue(Severity.MEDIUM, "REPEATED_SUBQUERY", "SELECT 절의 서브쿼리가 행마다 다시 실행됩니다", table,
					"바깥 쿼리가 돌려주는 행 수만큼 서브쿼리를 반복합니다. 목록이 길어지면 그만큼 느려집니다.",
					"서브쿼리를 `GROUP BY`로 한 번에 집계한 뒤 LEFT JOIN합니다. 몇 행만 보여 주는 화면이면 그대로 둬도 됩니다.", List.of(), null));
		}
		largeColumns(parsed);
	}

	private void largeColumns(SelectParser.Parsed parsed) {
		if (!(parsed.select() instanceof PlainSelect select) || parsed.tables().size() != 1
				|| !select.getSelectItems().toString().equals("[*]")) {
			return;
		}
		TableInfo table = schema.get(parsed.tables().iterator().next());
		List<String> large = table == null ? List.of() : table.columns()
			.entrySet()
			.stream()
			.filter(column -> LARGE_TYPES.contains(column.getValue()))
			.map(Map.Entry::getKey)
			.toList();
		if (!large.isEmpty()) {
			issues.add(new StaticIssue(Severity.LOW, "SELECT_LARGE_COLUMNS", "큰 컬럼까지 모두 읽습니다", table.name(),
					"SELECT *로 " + String.join(", ", large) + "까지 읽습니다. 이런 컬럼은 따로 저장된 페이지를 더 읽어야 할 때가 많습니다.",
					"화면에 필요한 컬럼만 적습니다.", List.of(), null));
		}
	}

	private String rewrite(String sql) {
		if (!(SelectParser.parse(sql).select() instanceof PlainSelect select)) {
			return null;
		}
		List<TableInfo> tables = Stream
			.concat(Stream.of(select.getFromItem()),
					select.getJoins() == null ? Stream.empty() : select.getJoins().stream().map(Join::getFromItem))
			.filter(Table.class::isInstance)
			.map(item -> schema.get(QueryShapeAnalyzer.clean(((Table) item).getName())))
			.filter(Objects::nonNull)
			.toList();
		return new ConditionRewriter(tables).rewrite(select).isEmpty() ? null : select.toString();
	}

	private void indexes(Select select) {
		List<TableUsage> usages = QueryShapeAnalyzer.analyze(select, schema);
		boolean anyFilter = usages.stream().anyMatch(StaticReview::hasFilter);
		for (TableUsage usage : usages) {
			TableInfo table = schema.get(usage.table);
			if (hasFilter(usage)) {
				filtered(table, usage);
			}
			else if (!usage.join.isEmpty() && anyFilter) {
				joined(table, usage);
			}
		}
		if (select instanceof PlainSelect plain) {
			or(plain);
			if (usages.size() == 1 && plain.getWhere() == null) {
				unfiltered(plain, schema.get(usages.getFirst().table), usages.getFirst());
			}
		}
	}

	private void filtered(TableInfo table, TableUsage usage) {
		Set<String> searched = new LinkedHashSet<>(usage.equality);
		searched.addAll(usage.range);
		Set<String> reachable = new HashSet<>(searched);
		reachable.addAll(usage.join);
		List<String> candidate = IndexRule.candidate(table, usage, true).orElse(List.of());
		if (table.indexes().stream().noneMatch(index -> reachable.contains(index.columns().getFirst()))) {
			if (!candidate.isEmpty()) {
				// 참/거짓만으로는 절반 가까이 남아 인덱스의 효과가 작다
				boolean flagsOnly = usage.sort.isEmpty() && searched.stream().allMatch(column -> FLAG_TYPES.contains(table.columns().get(column)));
				issues.add(new StaticIssue(flagsOnly ? Severity.LOW : bySize(Severity.HIGH, table), "MISSING_INDEX", "조건에 맞는 인덱스가 없습니다", table.name(),
						table.name() + " 테이블을 " + String.join(", ", searched) + "(으)로 찾는데 이 컬럼으로 시작하는 인덱스가 없어 전체를 읽습니다"
								+ rows(table) + ".",
						"조건과 정렬에 쓰는 컬럼으로 복합 인덱스를 추가합니다.", candidate, null));
			}
			return;
		}
		if (candidate.isEmpty() || findsOneRow(table, usage)) {
			return;
		}
		if (!usage.sort.isEmpty() && usage.range.isEmpty() && !sortedByPrimaryKey(table, usage)) {
			issues.add(new StaticIssue(bySize(Severity.MEDIUM, table), "SORT_WITHOUT_INDEX", "찾은 행을 매번 다시 정렬합니다", table.name(),
					"조건에 맞는 인덱스는 있지만 " + sortColumns(usage) + " 순서가 들어 있지 않아, 맞는 행을 모두 읽어 정렬한 뒤 잘라 냅니다.",
					"조건 컬럼 뒤에 정렬 컬럼을 붙인 인덱스를 쓰면 필요한 만큼만 읽고 멈춥니다.", candidate, null));
		}
		else if (searched.size() >= 2 && table.indexes().stream().noneMatch(index -> covered(index, searched) >= 2)) {
			issues.add(new StaticIssue(Severity.LOW, "PARTIAL_INDEX", "인덱스가 조건의 일부만 좁힙니다", table.name(),
					String.join(", ", searched) + " 조건 가운데 하나만 인덱스로 찾고 나머지는 행을 읽은 뒤 걸러 냅니다.",
					"지금 조건만으로 충분히 좁혀지면 그대로 두고, 읽는 행이 많으면 복합 인덱스로 바꿉니다.", candidate, null));
		}
	}

	private void joined(TableInfo table, TableUsage usage) {
		if (table.indexes().stream().anyMatch(index -> usage.join.contains(index.columns().getFirst()))) {
			return;
		}
		IndexRule.candidate(table, usage, false)
			.ifPresent(columns -> issues.add(new StaticIssue(bySize(Severity.HIGH, table), "JOIN_WITHOUT_INDEX",
					"조인 컬럼에 인덱스가 없습니다", table.name(),
					table.name() + " 테이블을 " + String.join(", ", usage.join) + "(으)로 조인하는데 인덱스가 없어, 짝을 찾을 때 전체를 읽습니다" + rows(table)
							+ ".",
					"조인 컬럼에 인덱스를 추가합니다.", columns, null)));
	}

	private void unfiltered(PlainSelect select, TableInfo table, TableUsage usage) {
		if (select.getLimit() != null && !usage.sort.isEmpty()) {
			IndexRule.candidate(table, usage, true)
				.ifPresent(columns -> issues.add(new StaticIssue(bySize(Severity.MEDIUM, table), "SORT_WITHOUT_INDEX",
						"몇 행을 얻으려고 전체를 정렬합니다", table.name(),
						"조건 없이 " + sortColumns(usage) + " 순서로 앞의 몇 행만 읽는데, 그 순서의 인덱스가 없어 모든 행을 정렬합니다" + rows(table) + ".",
						"정렬 컬럼에 인덱스를 추가합니다.", columns, null)));
		}
		else if (select.getLimit() == null && select.getGroupBy() == null && !select.getSelectItems().toString().contains("(")
				&& (table.estimatedRows() == UNKNOWN_ROWS || table.estimatedRows() >= SMALL_ROWS)) {
			issues.add(new StaticIssue(table.estimatedRows() >= MEDIUM_ROWS ? Severity.MEDIUM : Severity.LOW, "UNBOUNDED_READ",
					"조건 없이 테이블 전체를 가져옵니다", table.name(),
					"WHERE와 LIMIT이 없어 데이터가 늘어나는 만큼 느려지고 메모리도 많이 씁니다" + rows(table) + ".",
					"코드표처럼 늘 작은 테이블이 아니면 조건이나 LIMIT을 둡니다.", List.of(), null));
		}
	}

	/** OR는 갈래마다 인덱스가 있어야 전체를 읽지 않는다. */
	private void or(PlainSelect select) {
		if (select.getJoins() != null || !(select.getFromItem() instanceof Table from)
				|| !schema.containsKey(QueryShapeAnalyzer.clean(from.getName()))) {
			return;
		}
		TableInfo table = schema.get(QueryShapeAnalyzer.clean(from.getName()));
		for (var condition : OrRule.split(select.getWhere(), false)) {
			List<TableUsage> branches = OrRule.split(OrRule.unwrap(condition), true)
				.stream()
				.map(branch -> OrRule.usage(from, branch, schema))
				.toList();
			if (branches.size() < 2 || branches.stream().anyMatch(branch -> !hasFilter(branch))
					|| branches.stream().map(OrRule::leading).distinct().count() < 2) {
				continue;
			}
			branches.stream()
				.filter(branch -> !OrRule.hasIndex(table, branch))
				.flatMap(branch -> IndexRule.candidate(table, branch, true).stream())
				.distinct()
				.forEach(columns -> issues.add(new StaticIssue(bySize(Severity.MEDIUM, table), "OR_WITHOUT_INDEX",
						"OR의 한쪽에 인덱스가 없습니다", table.name(),
						"OR로 묶인 " + String.join(", ", branches.stream().map(OrRule::leading).distinct().toList())
								+ " 가운데 하나라도 인덱스가 없으면 테이블 전체를 읽습니다.",
						"갈래마다 인덱스를 갖추면 각각 찾아 합칠 수 있습니다.", columns, null)));
		}
	}

	private static boolean hasFilter(TableUsage usage) {
		return !usage.equality.isEmpty() || !usage.range.isEmpty();
	}

	/** 유니크 인덱스의 모든 컬럼이 등치 조건이면 많아야 한 행이라 더 좁힐 것이 없다. */
	private static boolean findsOneRow(TableInfo table, TableUsage usage) {
		return table.indexes().stream().anyMatch(index -> index.unique() && usage.equality.containsAll(index.columns()));
	}

	/** InnoDB의 보조 인덱스 끝에는 기본 키가 붙어 있어, 등치로 찾은 행은 이미 기본 키 순서다. */
	private static boolean sortedByPrimaryKey(TableInfo table, TableUsage usage) {
		return usage.sort.size() == 1 && table.indexes()
			.stream()
			.anyMatch(index -> index.name().equals("PRIMARY") && index.columns().equals(List.of(usage.sort.getFirst().column())))
				&& table.indexes().stream().anyMatch(index -> usage.equality.containsAll(index.columns()));
	}

	/** 인덱스의 앞에서부터 이어서 조건에 쓰인 컬럼 수 */
	private static long covered(IndexInfo index, Set<String> searched) {
		return index.columns().stream().takeWhile(searched::contains).count();
	}

	private static String sortColumns(TableUsage usage) {
		return String.join(", ", usage.sort.stream().map(SortColumn::column).toList());
	}

	private static String rows(TableInfo table) {
		return table.estimatedRows() == UNKNOWN_ROWS ? ""
				: String.format(Locale.ROOT, "(약 %,d행)", table.estimatedRows());
	}

	private static Severity bySize(Severity most, List<TableInfo> tables) {
		return tables.stream()
			.filter(Objects::nonNull)
			.map(table -> bySize(most, table))
			.min(Severity::compareTo)
			.orElse(most);
	}

	/** 작은 테이블은 전체를 읽어도 빠르므로 낮춘다. 행 수를 모르면 낮추지 않는다. */
	private static Severity bySize(Severity most, TableInfo table) {
		if (table.estimatedRows() == UNKNOWN_ROWS || table.estimatedRows() >= MEDIUM_ROWS) {
			return most;
		}
		return table.estimatedRows() < SMALL_ROWS || most == Severity.LOW ? Severity.LOW : Severity.MEDIUM;
	}

}
