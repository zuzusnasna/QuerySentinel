package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.PlainSelect;

/**
 * 서로 다른 컬럼을 OR로 묶어 테이블 전체를 읽는 쿼리. 갈래마다 인덱스가 있으면 MySQL이 합쳐 읽을 수 있으므로
 * 없는 인덱스를 먼저 채우고, 다 있는데도 전체를 읽으면 갈래별 조회로 나눈다.
 */
final class OrRule {

	private OrRule() {
	}

	static Optional<Draft> advise(AdvisorInput input) {
		if (!(SelectParser.parse(input.sql()).select() instanceof PlainSelect select) || select.getJoins() != null
				|| !(select.getFromItem() instanceof Table from)) {
			return Optional.empty();
		}
		TableInfo table = input.schema().get(QueryShapeAnalyzer.clean(from.getName()));
		List<Expression> conditions = split(select.getWhere(), false);
		List<Expression> ors = conditions.stream().filter(each -> unwrap(each) instanceof OrExpression).toList();
		boolean scansAll = input.current().getPlan().size() == 1
				&& input.current().getPlan().stream().allMatch(PlanRow::isFullTableScan);
		if (table == null || ors.size() != 1 || !scansAll) {
			return Optional.empty();
		}

		List<Expression> branches = split(unwrap(ors.getFirst()), true);
		List<TableUsage> usages = branches.stream().map(branch -> usage(from, branch, input)).toList();
		if (usages.stream().anyMatch(usage -> usage.equality.isEmpty() && usage.range.isEmpty())
				|| usages.stream().map(OrRule::leading).distinct().count() < 2) {
			return Optional.empty();
		}
		// candidate는 이미 맞는 인덱스가 있으면 비어 있다. 만들 수 없는 컬럼(TEXT 등)이면 아래에서 걸러진다
		List<List<String>> missing = usages.stream()
			.filter(usage -> !hasIndex(table, usage))
			.map(usage -> IndexRule.candidate(table, usage, true).orElse(null))
			.toList();
		if (missing.contains(null)) {
			return Optional.empty();
		}
		return missing.isEmpty() ? splitBranches(input, select, conditions, ors.getFirst(), branches)
				: Optional.of(addIndexes(input, table, missing.stream().distinct().toList(), usages));
	}

	private static Draft addIndexes(AdvisorInput input, TableInfo table, List<List<String>> missing,
			List<TableUsage> usages) {
		String rationale = String.format(
				"OR로 묶인 조건(%s)은 한쪽이라도 인덱스가 없으면 %s 테이블 전체를 읽습니다. 갈래마다 인덱스를 갖추면 각각 찾아 합칠 수 있습니다(index_merge).",
				usages.stream().map(OrRule::leading).collect(Collectors.joining(", ")), table.name());
		return new Draft("OR_INDEXES", Type.INDEX, IndexDdl.addAll(table, missing), null, null, rationale,
				RowPrediction.describe(input, input.matchingRows()), input.matchingRows());
	}

	/** 앞 갈래에 걸린 행을 뒤 갈래에서 빼므로 행이 겹치거나 빠지지 않는다. */
	private static Optional<Draft> splitBranches(AdvisorInput input, PlainSelect select, List<Expression> conditions,
			Expression or, List<Expression> branches) {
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
				"OR의 갈래마다 인덱스가 있는데도 테이블 전체를 읽습니다. 갈래별 조회로 나누면 각각 자기 인덱스를 씁니다. 앞에서 나온 행은 뒤에서 빼므로 중복은 생기지 않습니다.",
				RowPrediction.describe(input, input.matchingRows()), input.matchingRows()));
	}

	private static TableUsage usage(Table from, Expression branch, AdvisorInput input) {
		String sql = "SELECT 1 FROM " + from + " WHERE " + branch;
		return QueryShapeAnalyzer.analyze(SelectParser.parse(sql).select(), input.schema()).getFirst();
	}

	private static boolean hasIndex(TableInfo table, TableUsage usage) {
		return table.indexes().stream().anyMatch(index -> {
			String first = index.columns().getFirst();
			return usage.equality.contains(first) || usage.range.contains(first);
		});
	}

	private static String leading(TableUsage usage) {
		return usage.equality.isEmpty() ? usage.range.iterator().next() : usage.equality.iterator().next();
	}

	/** AND 또는 OR로 이어진 조건을 낱개로 나눈다. */
	private static List<Expression> split(Expression expression, boolean byOr) {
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

	private static Expression unwrap(Expression expression) {
		return expression instanceof ParenthesedExpressionList<?> group && group.size() == 1
				&& !(group.get(0) instanceof Column) ? unwrap(group.get(0)) : expression;
	}

}
