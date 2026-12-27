package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;

/** 쿼리 재작성 규칙: 인덱스를 막는 조건 풀기, 깊은 OFFSET을 지연 조인으로 바꾸기. */
final class RewriteRule {

	static final long DEEP_OFFSET = 10_000;

	private RewriteRule() {
	}

	/** 조건을 풀고, 푼 뒤에도 맞는 인덱스가 없으면 필요한 인덱스를 함께 낸다. */
	static Optional<Draft> unwrapConditions(AdvisorInput input) {
		Select select = SelectParser.parse(input.sql()).select();
		List<String> changes = unwrap(select, input.schema());
		if (changes.isEmpty()) {
			return Optional.empty();
		}
		List<TableUsage> usages = QueryShapeAnalyzer.analyze(select, input.schema());
		String ddl = usages.size() != 1 ? null
				: fallbackIndex(input.schema().get(usages.getFirst().table), usages.getFirst())
						.or(() -> supportingIndex(input.schema().get(usages.getFirst().table), usages.getFirst())).orElse(null);
		String rationale = String.join(" ", changes) + (ddl == null ? "" : " 바꾼 조건이 쓸 인덱스가 없어 함께 추가합니다.");
		Long predicted = RowPrediction.rows(input, select, false);
		return Optional.of(new Draft("UNWRAP_CONDITION", Type.REWRITE, ddl, select.toString(), null, rationale,
				RowPrediction.describe(input, predicted), predicted));
	}

	/** select와 그 안의 서브쿼리에서 인덱스를 막는 조건을 직접 풀고, 바꾼 내용을 돌려준다. */
	static List<String> unwrap(Select select, Map<String, TableInfo> schema) {
		List<PlainSelect> selects = ConditionScan.of(select).selects;
		// 같은 별칭이 두 곳에서 다른 테이블을 가리키면 바깥 것으로 쓰지 않는다
		Map<String, TableInfo> all = new LinkedHashMap<>();
		Set<String> reused = new HashSet<>();
		selects.forEach(each -> tablesOf(each, schema).forEach((alias, table) -> {
			if (all.putIfAbsent(alias, table) != null && all.get(alias) != table) {
				reused.add(alias);
			}
		}));
		all.keySet().removeAll(reused);
		return selects.stream().flatMap(each -> new ConditionRewriter(tablesOf(each, schema), schema, all).rewrite(each).stream()).toList();
	}

	private static Map<String, TableInfo> tablesOf(PlainSelect select, Map<String, TableInfo> schema) {
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		Stream.concat(Stream.of(select.getFromItem()),
					select.getJoins() == null ? Stream.empty() : select.getJoins().stream().map(Join::getFromItem))
			.filter(Table.class::isInstance)
			.map(Table.class::cast)
			.filter(table -> schema.containsKey(QueryShapeAnalyzer.clean(table.getName())))
			.forEach(table -> tables.put(QueryShapeAnalyzer.clean(table.getAlias() == null ? table.getName() : table.getAlias().getName()),
					schema.get(QueryShapeAnalyzer.clean(table.getName()))));
		return tables;
	}

	/** {@code a >= 값 OR (a IS NULL AND b >= 값)}은 (a, b) 인덱스 하나로 두 갈래를 모두 찾는다. */
	private static Optional<String> fallbackIndex(TableInfo table, TableUsage usage) {
		if (usage.fallback == null) {
			return Optional.empty();
		}
		List<String> columns = Stream.concat(usage.equality.stream(), Stream.concat(usage.range.stream().limit(1), Stream.of(usage.fallback))).distinct().toList();
		boolean exists = table.indexes().stream().anyMatch(index -> index.names().size() >= columns.size() && index.names().subList(0, columns.size()).equals(columns));
		return exists ? Optional.empty() : Optional.of(IndexDdl.create(table, columns));
	}

	/** 바꾼 쿼리의 조건 컬럼으로 시작하는 인덱스가 하나도 없을 때만 새 인덱스를 낸다. */
	private static Optional<String> supportingIndex(TableInfo table, TableUsage usage) {
		return usage.isIndexed(table) ? Optional.empty()
				: IndexRule.candidate(table, usage, true).map(columns -> IndexDdl.create(table, columns));
	}

	/** {@code LIMIT n OFFSET 큰 값}: 기본 키만 먼저 건너뛰고, 필요한 행만 본문을 읽는다. */
	static Optional<Draft> deferDeepOffset(AdvisorInput input) {
		if (!(SelectParser.parse(input.sql()).select() instanceof PlainSelect select) || select.getJoins() != null
				|| select.getGroupBy() != null || select.getDistinct() != null || select.getHaving() != null
				|| select.getOrderByElements() == null || offset(select) < DEEP_OFFSET
				|| !(select.getFromItem() instanceof Table from)) {
			return Optional.empty();
		}
		TableInfo table = input.schema().get(QueryShapeAnalyzer.clean(from.getName()));
		String key = table == null ? null : singleColumnPrimaryKey(table);
		// 상위 SELECT 절이 단순 컬럼일 때만 이름이 겹치지 않고 의미가 같다
		boolean plainColumns = select.getSelectItems().stream().map(SelectItem::getExpression).allMatch(RewriteRule::isPlain);
		if (key == null || !plainColumns) {
			return Optional.empty();
		}
		List<TableUsage> usages = QueryShapeAnalyzer.analyze(select, input.schema());
		if (usages.size() != 1 || usages.getFirst().sort.isEmpty()) {
			return Optional.empty();
		}

		String orderBy = select.getOrderByElements().stream().map(Object::toString).collect(Collectors.joining(", "));
		String items = select.getSelectItems().stream().map(Object::toString).collect(Collectors.joining(", "));
		String where = select.getWhere() == null ? "" : " WHERE " + select.getWhere();
		FromItem source = select.getFromItem();
		String rewritten = String.format(Locale.ROOT,
				"SELECT %s FROM %s JOIN (SELECT `%s` FROM %s%s ORDER BY %s LIMIT %d OFFSET %d) AS qs_page USING (`%s`) ORDER BY %s",
				items, source, key, source, where, orderBy, rowCount(select), offset(select), key, orderBy);

		// 정렬이 기본 키여도 조건 컬럼의 인덱스가 없으면 전체를 읽는다. 이미 맞는 인덱스가 있으면 candidate가 비어 있다
		String ddl = IndexRule.sortFirst(table, usages.getFirst(), true).or(() -> IndexRule.candidate(table, usages.getFirst(), true)).map(columns -> IndexDdl.create(table, columns)).orElse(null);
		return Optional.of(new Draft("DEFER_OFFSET", Type.REWRITE, ddl, rewritten, null,
				String.format(Locale.ROOT,
						"OFFSET %,d 때문에 버릴 행까지 모든 컬럼을 읽습니다. 기본 키만으로 먼저 건너뛴 뒤 필요한 %d행만 본문을 읽습니다. 다음 페이지만 넘기는 화면이라면 `WHERE %s > 마지막 값` 방식이 더 빠르지만 결과의 의미가 달라져 자동으로 제안하지 않습니다.",
						offset(select), rowCount(select), key),
				String.format(Locale.ROOT, "건너뛸 %,d행은 인덱스로만 지나가고, 본문은 %d행만 읽을 것으로 예상합니다. 읽는 행 수는 비슷해도 한 행당 비용이 줄어 시간이 짧아집니다.",
						offset(select), rowCount(select)),
				null));
	}

	private static boolean isPlain(Expression expression) {
		return expression instanceof Column;
	}

	private static String singleColumnPrimaryKey(TableInfo table) {
		return table.indexes()
			.stream()
			.filter(index -> index.name().equals("PRIMARY") && index.columns().size() == 1)
			.map(IndexInfo::columns)
			.map(List::getFirst)
			.findFirst()
			.orElse(null);
	}

	/** {@code LIMIT n OFFSET m}과 {@code LIMIT m, n}을 모두 읽는다. 상수가 아니면 0이다. */
	private static long offset(PlainSelect select) {
		if (select.getOffset() != null) {
			return constant(select.getOffset().getOffset());
		}
		return select.getLimit() == null ? 0 : constant(select.getLimit().getOffset());
	}

	private static long rowCount(PlainSelect select) {
		return select.getLimit() == null ? 0 : constant(select.getLimit().getRowCount());
	}

	private static long constant(Expression expression) {
		return expression instanceof LongValue number ? number.getValue() : 0;
	}

}
