package com.querysentinel.advisor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import com.querysentinel.measure.TableInfo;
import java.util.LinkedHashMap;
import java.util.Map;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;

/** 쿼리와 그 안의 서브쿼리에서 인덱스를 막거나 행을 많이 읽게 하는 표현을 모은다. */
final class ConditionScan {

	/** 서브쿼리와 CTE까지, 조건을 볼 수 있는 모든 SELECT */
	final List<PlainSelect> selects = new ArrayList<>();

	/** 컬럼을 함수나 연산으로 감싼 비교 */
	final Set<String> wrapped = new LinkedHashSet<>();

	final Set<String> wildcards = new LinkedHashSet<>();

	/** =이나 IN으로 따옴표 없는 정수와 비교한 컬럼 이름. 문자 컬럼이면 형변환이 일어난다 */
	final Set<String> comparedWithNumbers = new LinkedHashSet<>();

	/** CTE가 가린 이름. 스키마 정보의 테이블과 다를 수 있다 */
	private final Set<String> shadowed = new LinkedHashSet<>();

	boolean random;

	boolean repeatedSubquery;

	boolean variableOffset;

	long offset;

	private ConditionScan() {
	}

	static ConditionScan of(Select select) {
		ConditionScan scan = new ConditionScan();
		scan.visit(select);
		return scan;
	}

	/** 이름만 같고 실제로는 다를 수 있는 테이블을 뺀 스키마. 그 테이블의 기본 키나 자료형을 믿고 바꾸면 결과가 달라진다 */
	static Map<String, TableInfo> trusted(Select select, Map<String, TableInfo> schema) {
		Set<String> other = of(select).shadowed;
		if (other.isEmpty()) {
			return schema;
		}
		Map<String, TableInfo> kept = new LinkedHashMap<>(schema);
		kept.keySet().removeAll(other);
		return kept;
	}

	private void visit(Select select) {
		if (select.getWithItemsList() != null) {
			select.getWithItemsList().forEach(with -> shadowed.add(QueryShapeAnalyzer.clean(with.getAliasName())));
			select.getWithItemsList().forEach(with -> visit(with.getSelect()));
		}
		if (select.getOrderByElements() != null) {
			random |= select.getOrderByElements()
				.stream()
				.anyMatch(element -> element.getExpression() instanceof Function function
						&& List.of("RAND", "RANDOM").contains(function.getName().toUpperCase(Locale.ROOT)));
		}
		Expression skipped = select.getOffset() != null ? select.getOffset().getOffset()
				: select.getLimit() == null ? null : select.getLimit().getOffset();
		if (skipped instanceof LongValue number) {
			offset = Math.max(offset, number.getValue());
		}
		else {
			variableOffset |= skipped != null;
		}
		switch (select) {
			case ParenthesedSelect parenthesed -> visit(parenthesed.getSelect());
			case SetOperationList union -> union.getSelects().forEach(this::visit);
			case PlainSelect plain -> visitPlain(plain);
			default -> {
			}
		}
	}

	private void visitPlain(PlainSelect select) {
		selects.add(select);
		source(select.getFromItem());
		if (select.getJoins() != null) {
			for (Join join : select.getJoins()) {
				source(join.getFromItem());
				join.getOnExpressions().forEach(this::condition);
			}
		}
		condition(select.getWhere());
		select.getSelectItems().forEach(item -> {
			if (item.getExpression() instanceof ParenthesedSelect scalar) {
				visit(scalar);
				repeatedSubquery |= select.getFromItem() != null && isCorrelated(scalar);
			}
		});
	}

	private void source(FromItem item) {
		if (item instanceof ParenthesedSelect derived) {
			visit(derived);
		}
	}

	/** 자기 FROM에 없는 별칭을 WHERE에서 쓰면 바깥 행마다 다시 실행된다. */
	private static boolean isCorrelated(ParenthesedSelect scalar) {
		if (!(scalar.getSelect() instanceof PlainSelect inner) || inner.getWhere() == null || inner.getFromItem() == null) {
			return false;
		}
		List<FromItem> sources = new ArrayList<>(List.of(inner.getFromItem()));
		if (inner.getJoins() != null) {
			inner.getJoins().forEach(join -> sources.add(join.getFromItem()));
		}
		Set<String> own = new LinkedHashSet<>();
		for (FromItem source : sources) {
			own.add(QueryShapeAnalyzer.clean(source.getAlias() == null ? source.toString() : source.getAlias().getName()));
		}
		boolean[] outer = { false };
		inner.getWhere().accept(new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				String qualifier = column.getTable() == null ? null : column.getTable().getName();
				outer[0] |= qualifier != null && !own.contains(QueryShapeAnalyzer.clean(qualifier));
				return null;
			}
		}, null);
		return outer[0];
	}

	private void condition(Expression expression) {
		switch (expression) {
			case null -> {
			}
			case AndExpression and -> both(and);
			case OrExpression or -> both(or);
			case ParenthesedExpressionList<?> group when group.size() == 1 -> condition(group.get(0));
			case LikeExpression like -> {
				wrapped(like, like.getLeftExpression());
				if (!like.isNot() && startsWithWildcard(like.getRightExpression())) {
					wildcards.add(plain(like));
				}
			}
			case ComparisonOperator comparison -> {
				if (comparison instanceof EqualsTo) {
					numberCompared(comparison.getLeftExpression(), comparison.getRightExpression());
					numberCompared(comparison.getRightExpression(), comparison.getLeftExpression());
				}
				wrapped(comparison, comparison.getLeftExpression());
				if (!containsColumn(comparison.getLeftExpression())) {
					wrapped(comparison, comparison.getRightExpression());
				}
				subquery(comparison.getRightExpression());
			}
			case Between between -> wrapped(between, between.getLeftExpression());
			case InExpression in -> {
				if (in.getRightExpression() instanceof ParenthesedExpressionList<?> values && values.stream().allMatch(LongValue.class::isInstance)) {
					numberCompared(in.getLeftExpression(), values.get(0));
				}
				wrapped(in, in.getLeftExpression());
				subquery(in.getRightExpression());
			}
			case ExistsExpression exists -> subquery(exists.getRightExpression());
			case NotExpression not -> condition(not.getExpression());
			default -> {
			}
		}
	}

	private void numberCompared(Expression column, Expression value) {
		if (column instanceof Column found && value instanceof LongValue) {
			comparedWithNumbers.add(QueryShapeAnalyzer.clean(found.getColumnName()));
		}
	}

	private void both(BinaryExpression expression) {
		condition(expression.getLeftExpression());
		condition(expression.getRightExpression());
	}

	private void subquery(Expression expression) {
		if (expression instanceof Select select) {
			visit(select);
		}
	}

	/** CASE로 상태를 계산하는 조건은 컬럼을 그대로 두는 꼴로 바꿀 수 없어 넘어간다. */
	/** 이유 문장에서 `로 감싸므로 이름을 감싼 `는 뺀다 */
	private static String plain(Expression condition) {
		return condition.toString().replace("`", "");
	}

	private void wrapped(Expression condition, Expression side) {
		if (side instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			wrapped(condition, group.get(0));
			return;
		}
		boolean plain = side instanceof Column || side instanceof Select || side instanceof CaseExpression
				|| side instanceof ParenthesedExpressionList<?> list && list.stream().allMatch(Column.class::isInstance);
		if (!plain && containsColumn(side)) {
			wrapped.add(plain(condition));
		}
	}

	private static boolean startsWithWildcard(Expression pattern) {
		if (pattern instanceof Function concat && "CONCAT".equalsIgnoreCase(concat.getName())
				&& concat.getParameters() != null && !concat.getParameters().isEmpty()) {
			return startsWithWildcard(concat.getParameters().get(0));
		}
		return pattern instanceof StringValue text && text.getValue().startsWith("%");
	}

	private static boolean containsColumn(Expression expression) {
		return QueryShapeAnalyzer.containsColumn(expression);
	}

}
