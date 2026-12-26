package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/**
 * 서로 다른 컬럼을 OR로 묶어 테이블 전체를 읽는 쿼리. 갈래마다 인덱스가 있으면 MySQL이 합쳐 읽을 수 있으므로
 * 없는 인덱스를 먼저 채우고, 다 있는데도 전체를 읽으면 갈래별 조회로 나눈다.
 */
final class OrRule {

	private OrRule() {
	}

	static Optional<Draft> advise(AdvisorInput input) {
		Select select = SelectParser.parse(input.sql()).select();
		return QueryShapeAnalyzer.analyze(select, input.schema())
			.stream()
			.filter(usage -> usage.ors.size() == 1)
			.flatMap(usage -> advise(input, select, usage).stream())
			.findFirst()
			.or(() -> unionAcrossJoin(select, input.schema()).map(rewritten -> new Draft("SPLIT_OR", Type.REWRITE, null, rewritten, null,
					"OR의 조건이 서로 다른 테이블에 걸려 있어 조인한 뒤에야 거를 수 있습니다. 조건별로 나눠 각 테이블의 인덱스로 시작하고 UNION으로 합칩니다. 결과에 기본 키가 있어 겹치는 행만 합쳐집니다.",
					RowPrediction.describe(input, null), null)));
	}

	/**
	 * {@code a JOIN b ON b.유니크키 = a.fk WHERE a.x = 1 OR b.y = 2}. a의 행마다 짝이 하나뿐이고 결과에 a의 기본 키가 있으면,
	 * 조건별 조회의 UNION과 행이 같다.
	 */
	static Optional<String> unionAcrossJoin(Select select, Map<String, TableInfo> schema) {
		if (!(select instanceof PlainSelect plain) || plain.getJoins() == null || plain.getWhere() == null || plain.getDistinct() != null || plain.getGroupBy() != null
				|| plain.getHaving() != null || plain.getOrderByElements() != null || plain.getLimit() != null || plain.getOffset() != null || plain.getFetch() != null
				|| plain.getWithItemsList() != null || !(plain.getFromItem() instanceof Table from) || !plain.getJoins().stream().allMatch(RelationRule::isInner)) {
			return Optional.empty();
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		if (!RelationRule.add(tables, from, schema)) {
			return Optional.empty();
		}
		for (Join join : plain.getJoins()) {
			Table table = (Table) join.getFromItem();
			Set<String> before = new HashSet<>(tables.keySet());
			if (!RelationRule.add(tables, table, schema) || join.getOnExpressions().size() != 1
					|| !(join.getOnExpressions().iterator().next() instanceof EqualsTo on) || !(on.getLeftExpression() instanceof Column left)
					|| !(on.getRightExpression() instanceof Column right)) {
				return Optional.empty();
			}
			String added = RelationRule.alias(table);
			Column own = added.equals(RelationRule.owner(left, tables)) ? left : right;
			Column other = own == left ? right : left;
			String key = QueryShapeAnalyzer.clean(own.getColumnName());
			if (!added.equals(RelationRule.owner(own, tables)) || !before.contains(RelationRule.owner(other, tables))
					|| tables.get(added).indexes().stream().noneMatch(index -> index.unique() && !index.isPartial() && index.columns().equals(List.of(key)))) {
				return Optional.empty();
			}
		}
		String driving = RelationRule.alias(from);
		List<String> primary = RelationRule.primaryKey(tables.get(driving));
		Set<String> selected = plain.getSelectItems().stream().map(SelectItem::getExpression).filter(Column.class::isInstance).map(Column.class::cast)
			.filter(column -> driving.equals(RelationRule.owner(column, tables))).map(column -> QueryShapeAnalyzer.clean(column.getColumnName())).collect(Collectors.toSet());
		if (primary.isEmpty() || !selected.containsAll(primary) || !plain.getSelectItems().stream().allMatch(item -> item.getExpression() instanceof Column)) {
			return Optional.empty();
		}
		List<Expression> conditions = split(plain.getWhere(), false);
		List<Expression> ors = conditions.stream().filter(each -> unwrap(each) instanceof OrExpression).toList();
		if (ors.size() != 1) {
			return Optional.empty();
		}
		List<Expression> branches = split(unwrap(ors.getFirst()), true);
		Set<String> filtered = new HashSet<>();
		for (Expression branch : branches) {
			Expression test = unwrap(branch);
			Expression left = test instanceof BinaryExpression comparison ? comparison.getLeftExpression()
					: test instanceof InExpression in ? in.getLeftExpression() : test instanceof Between between ? between.getLeftExpression() : null;
			Set<String> used = RelationRule.owners(test, tables);
			// 갈래마다 인덱스로 시작하지 못하면 나눈 만큼 더 읽는다
			if (!(left instanceof Column column) || used == null || used.size() != 1 || tables.get(used.iterator().next()).indexes().stream()
				.noneMatch(index -> index.columns().getFirst().equals(QueryShapeAnalyzer.clean(column.getColumnName())))) {
				return Optional.empty();
			}
			filtered.add(used.iterator().next());
		}
		if (filtered.size() < 2) {
			return Optional.empty();
		}
		String rest = conditions.stream().filter(each -> each != ors.getFirst()).map(each -> " AND " + each).collect(Collectors.joining());
		Expression where = plain.getWhere();
		List<String> parts = new ArrayList<>();
		for (Expression branch : branches) {
			plain.setWhere(ConditionRewriter.parse("(" + branch + ")" + rest));
			parts.add(plain.toString());
		}
		plain.setWhere(where);
		return Optional.of(String.join(" UNION ", parts));
	}

	private static Optional<Draft> advise(AdvisorInput input, Select select, TableUsage usage) {
		PlanRow row = IndexRule.planRow(input.current().getPlan(), usage.alias).orElse(null);
		if (row == null || !IndexRule.readsWholeTable(row) || IndexRule.alreadyReadsFew(input, row)) {
			return Optional.empty();
		}
		TableInfo table = input.schema().get(usage.table);
		List<TableUsage> usages = usage.ors.getFirst();
		// candidate는 이미 맞는 인덱스가 있으면 비어 있다. 만들 수 없는 컬럼(TEXT 등)이면 아래에서 걸러진다
		List<List<String>> missing = usages.stream()
			.filter(branch -> !branch.isIndexed(table))
			.map(branch -> IndexRule.candidate(table, branch, true).orElse(null))
			.toList();
		if (missing.contains(null)) {
			return Optional.empty();
		}
		if (missing.isEmpty()) {
			return row.isFullTableScan() && select instanceof PlainSelect plain && plain.getJoins() == null
					&& input.current().getPlan().size() == 1 ? splitBranches(input, plain) : Optional.empty();
		}
		return IndexRule.readsTooMuch(input, row, input.matchingRows(), false) ? Optional.empty()
				: Optional.of(addIndexes(input, table, missing.stream().distinct().toList(), usages));
	}

	private static Draft addIndexes(AdvisorInput input, TableInfo table, List<List<String>> missing,
			List<TableUsage> usages) {
		String rationale = String.format(
				"OR로 묶인 조건(%s)은 한쪽이라도 인덱스가 없으면 %s 테이블 전체를 읽습니다. 조건마다 인덱스가 있으면 따로 찾아 합칠 수 있습니다(index_merge).",
				usages.stream().map(TableUsage::leading).collect(Collectors.joining(", ")), table.name());
		return new Draft("OR_INDEXES", Type.INDEX, IndexDdl.addAll(table, missing), null, null, rationale,
				RowPrediction.describe(input, input.matchingRows()), input.matchingRows());
	}

	/** 앞 갈래에 걸린 행을 뒤 갈래에서 빼므로 행이 겹치거나 빠지지 않는다. */
	private static Optional<Draft> splitBranches(AdvisorInput input, PlainSelect select) {
		List<Expression> conditions = split(select.getWhere(), false);
		Expression or = conditions.stream().filter(each -> unwrap(each) instanceof OrExpression).findFirst().orElse(null);
		if (or == null) {
			return Optional.empty();
		}
		List<Expression> branches = split(unwrap(or), true);
		boolean simple = select.getOrderByElements() == null && select.getLimit() == null && select.getOffset() == null
				&& select.getGroupBy() == null && select.getHaving() == null && select.getDistinct() == null
				&& select.getSelectItems().stream().noneMatch(item -> item.getExpression() instanceof Function);
		if (!simple) {
			return Optional.empty();
		}
		String rest = conditions.stream()
			.filter(condition -> condition != or)
			.map(condition -> " AND " + condition)
			.collect(Collectors.joining());
		String head = "SELECT " + select.getSelectItems().stream().map(Object::toString).collect(Collectors.joining(", "))
				+ " FROM " + select.getFromItem() + " WHERE ";
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < branches.size(); i++) {
			String earlier = branches.subList(0, i)
				.stream()
				.map(branch -> " AND (" + branch + ") IS NOT TRUE")
				.collect(Collectors.joining());
			parts.add(head + "(" + branches.get(i) + ")" + rest + earlier);
		}
		String rewritten = String.join(" UNION ALL ", parts);
		return Optional.of(new Draft("SPLIT_OR", Type.REWRITE, null, rewritten, null,
				"OR의 조건마다 인덱스가 있는데도 테이블 전체를 읽습니다. 조건별로 조회를 나누면 각 조건에 맞는 인덱스를 씁니다. 앞에서 나온 행은 뒤에서 빼므로 중복은 생기지 않습니다.",
				RowPrediction.describe(input, input.matchingRows()), input.matchingRows()));
	}

	/** AND 또는 OR로 이어진 조건을 낱개로 나눈다. */
	static List<Expression> split(Expression expression, boolean byOr) {
		List<Expression> parts = new ArrayList<>();
		collect(expression, byOr, parts);
		return parts;
	}

	private static void collect(Expression expression, boolean byOr, List<Expression> parts) {
		Expression inner = expression == null ? null : unwrap(expression);
		if (byOr && inner instanceof OrExpression or) {
			collect(or.getLeftExpression(), true, parts);
			collect(or.getRightExpression(), true, parts);
		}
		else if (!byOr && inner instanceof AndExpression and) {
			collect(and.getLeftExpression(), false, parts);
			collect(and.getRightExpression(), false, parts);
		}
		else if (expression != null) {
			parts.add(expression);
		}
	}

	static Expression unwrap(Expression expression) {
		return expression instanceof ParenthesedExpressionList<?> group && group.size() == 1
				&& !(group.get(0) instanceof Column) ? unwrap(group.get(0)) : expression;
	}

}
