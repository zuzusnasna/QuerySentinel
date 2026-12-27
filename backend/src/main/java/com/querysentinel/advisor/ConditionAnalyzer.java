package com.querysentinel.advisor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.OldOracleJoinBinaryExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/** WHERE와 ON의 조건을 테이블별 {@link TableUsage}에 적는다. 서브쿼리는 {@link QueryShapeAnalyzer}에 맡긴다. */
final class ConditionAnalyzer {

	private static final Set<String> TEXTS = Set.of("char", "varchar", "text");

	private final QueryShapeAnalyzer query;

	ConditionAnalyzer(QueryShapeAnalyzer query) {
		this.query = query;
	}

	private void weak(Expression side, List<TableUsage> own, List<TableUsage> scope) {
		QueryShapeAnalyzer.Resolved column = query.resolve(side, scope);
		if (column != null && own.contains(column.usage()) && !column.usage().nullable) {
			column.usage().weak.add(column.name());
		}
	}

	void condition(Expression expression, List<TableUsage> own, List<TableUsage> scope) {
		switch (expression) {
			case null -> {
			}
			case AndExpression and -> {
				condition(and.getLeftExpression(), own, scope);
				condition(and.getRightExpression(), own, scope);
			}
			case ParenthesedExpressionList<?> group when group.size() == 1 -> condition(group.get(0), own, scope);
			case EqualsTo equals -> {
				nullMatches(equals, own, scope);
				equality(equals, own, scope);
			}
			case IsNullExpression isNull when isNull.isNot() -> weak(isNull.getLeftExpression(), own, scope);
			case IsNullExpression isNull -> {
				QueryShapeAnalyzer.Resolved column = query.resolve(isNull.getLeftExpression(), scope);
				// 외부 조인에서 짝이 없는 행을 고르는 IS NULL은 인덱스로 찾을 수 없다
				if (column != null && own.contains(column.usage()) && !column.usage().nullable) {
					column.usage().equality.add(column.name());
					column.usage().nulls.add(column.name());
				}
			}
			case OrExpression or -> alternatives(or, own, scope);
			case OldOracleJoinBinaryExpression e when e instanceof GreaterThan || e instanceof GreaterThanEquals || e instanceof MinorThan
					|| e instanceof MinorThanEquals -> {
				nullMatches(e, own, scope);
				range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			}
			case Between between when !between.isNot() && QueryShapeAnalyzer.containsColumn(between.getBetweenExpressionStart()) -> {
				QueryShapeAnalyzer.Resolved column = query.resolve(between.getLeftExpression(), scope);
				if (column != null && own.contains(column.usage())) {
					column.usage().joinRange.add(column.name());
				}
			}
			case Between between when !between.isNot() && !QueryShapeAnalyzer.containsColumn(between.getBetweenExpressionStart())
					&& !QueryShapeAnalyzer.containsColumn(between.getBetweenExpressionEnd()) ->
				range(between.getLeftExpression(), null, own, scope);
			case LikeExpression like when !like.isNot() && like.getLikeKeyWord() == LikeExpression.KeyWord.LIKE && isPrefixPattern(like.getRightExpression()) -> {
				range(like.getLeftExpression(), null, own, scope);
				Optional.ofNullable(query.resolve(like.getLeftExpression(), scope)).filter(column -> own.contains(column.usage()))
					.ifPresent(column -> column.usage().liked.add(column.name()));
			}
			case InExpression in when !in.isNot() && in.getLeftExpression() instanceof ParenthesedExpressionList<?> row && row.size() > 1
					&& !(in.getRightExpression() instanceof Select) -> {
				// (a, b) IN ((1, 2), ...)는 컬럼마다 정확한 값을 찾는다
				row.stream().map(each -> query.resolve(each, scope)).filter(column -> column != null && own.contains(column.usage())).forEach(column -> {
					column.usage().range.add(column.name());
					column.usage().listed.add(column.name());
				});
			}
			case InExpression in -> {
				if (in.isNot() && !(in.getRightExpression() instanceof Select)) {
					weak(in.getLeftExpression(), own, scope);
				}
				if (in.getRightExpression() instanceof Select subquery) {
					int before = query.usages.size();
					comparedWithSubquery(in.isNot() ? null : query.resolve(in.getLeftExpression(), scope), subquery, own, scope);
					if (in.isNot()) {
						searchedByValue(subquery, before);
					}
				}
				else if (!in.isNot()) {
					// IN 목록은 여러 지점을 찾으므로 뒤 컬럼의 정렬에 쓸 수 없다. 범위로 다룬다
					range(in.getLeftExpression(), null, own, scope);
					Optional.ofNullable(query.resolve(in.getLeftExpression(), scope)).filter(column -> own.contains(column.usage()))
						.ifPresent(column -> column.usage().listed.add(column.name()));
				}
			}
			case ExistsExpression exists when exists.getRightExpression() instanceof Select subquery -> {
				int before = query.usages.size();
				query.visit(subquery, scope);
				// 범위로 먼저 좁혀 모아 두는 편이, 바깥 행마다 찾는 것보다 적게 읽는다
				query.usages.subList(before, query.usages.size())
					.stream()
					.filter(usage -> usage.equality.isEmpty() && !usage.range.isEmpty())
					.forEach(usage -> usage.correlated = false);
			}
			case NotExpression not when not.getExpression() instanceof ExistsExpression -> condition(not.getExpression(), own, scope);
			// <=> 상수는 NULL 상수가 아니면 = 과 같은 범위를 찾는다
			case BinaryExpression same when same.getStringExpression().equals("<=>") && !(same.getRightExpression() instanceof NullValue) -> {
				QueryShapeAnalyzer.Resolved column = query.resolve(same.getLeftExpression(), scope);
				if (column != null && own.contains(column.usage()) && !QueryShapeAnalyzer.containsColumn(same.getRightExpression())) {
					column.usage().equality.add(column.name());
				}
			}
			case Column flag -> Optional.ofNullable(query.resolve(flag, own)).ifPresent(column -> column.usage().truthy.add(column.name()));
			default -> {
			}
		}
	}

	/** 바깥 행과 상관없는 서브쿼리의 결과와 비교하는 컬럼은, 그 결과로 행을 찾을 수 있다. 이미 인덱스가 있으면 적지 않는다. */
	private void comparedWithSubquery(QueryShapeAnalyzer.Resolved column, Select subquery, List<TableUsage> own, List<TableUsage> scope) {
		int before = query.usages.size();
		query.visit(subquery, scope);
		if (column != null && own.contains(column.usage()) && query.usages.subList(before, query.usages.size()).stream().noneMatch(usage -> usage.correlated)
				&& query.schema.get(column.usage().table).indexes().stream().noneMatch(index -> index.columns().getFirst().equals(column.name()))) {
			column.usage().derivedJoin.add(column.name());
		}
	}

	/** NOT IN 서브쿼리가 컬럼 하나만 고르면, 그 컬럼의 인덱스로 바깥 값을 하나씩 찾을 수 있다. */
	private void searchedByValue(Select subquery, int before) {
		if (!(subquery instanceof ParenthesedSelect parenthesed) || !(parenthesed.getSelect() instanceof PlainSelect plain) || plain.getSelectItems().size() != 1
				|| plain.getJoins() != null || plain.getGroupBy() != null) {
			return;
		}
		QueryShapeAnalyzer.Resolved selected = query.resolve(plain.getSelectItem(0).getExpression(), query.usages.subList(before, query.usages.size()));
		if (selected != null && selected.usage().equality.isEmpty() && selected.usage().range.isEmpty() && !selected.usage().correlated) {
			selected.usage().derivedJoin.add(selected.name());
		}
	}

	private void alternatives(OrExpression or, List<TableUsage> own, List<TableUsage> scope) {
		List<List<TableUsage>> branches = new ArrayList<>();
		for (Expression branch : OrRule.split(or, true)) {
			List<TableUsage> copies = own.stream().map(usage -> {
				TableUsage copy = new TableUsage(usage.alias, usage.table);
				copy.nullable = usage.nullable;
				return copy;
			}).toList();
			List<TableUsage> visible = scope.stream().map(usage -> own.contains(usage) ? copies.get(own.indexOf(usage)) : usage).toList();
			new ConditionAnalyzer(new QueryShapeAnalyzer(query.schema)).condition(branch, copies, visible);
			branches.add(copies);
		}
		boolean everyBranchFilters = branches.stream().allMatch(copies -> copies.stream().anyMatch(TableUsage::hasFilter));
		boolean oneTableCovers = IntStream.range(0, own.size()).anyMatch(i -> branches.stream().allMatch(copies -> copies.get(i).hasFilter()));
		if (everyBranchFilters && !oneTableCovers) {
			IntStream.range(0, own.size()).filter(i -> branches.stream().anyMatch(copies -> copies.get(i).hasFilter()))
				.forEach(i -> own.get(i).orAcrossTables = true);
		}
		for (int i = 0; i < own.size(); i++) {
			int table = i;
			List<TableUsage> each = branches.stream().map(copies -> copies.get(table)).toList();
			if (!each.stream().allMatch(TableUsage::hasFilter)) {
				continue;
			}
			if (each.stream().map(TableUsage::leading).distinct().count() == 1) {
				// 같은 컬럼끼리의 OR는 IN 목록과 같다
				String leading = each.getFirst().leading();
				own.get(i).range.add(leading);
				for (TableUsage branch : each) {
					if (branch.nulls.contains(leading)) {
						TableUsage usage = own.get(i);
						branch.range.stream().filter(column -> !column.equals(leading)).findFirst().ifPresent(column -> usage.fallback = column);
					}
				}
			}
			else {
				own.get(i).ors.add(each);
			}
		}
	}

	private void equality(EqualsTo equals, List<TableUsage> own, List<TableUsage> scope) {
		QueryShapeAnalyzer.Resolved left = query.resolve(equals.getLeftExpression(), scope);
		QueryShapeAnalyzer.Resolved right = query.resolve(equals.getRightExpression(), scope);
		numberCompared(left, equals.getRightExpression(), own, scope);
		numberCompared(right, equals.getLeftExpression(), own, scope);
		if (left != null && right != null) {
			for (QueryShapeAnalyzer.Resolved side : List.of(left, right)) {
				if (left.usage() != right.usage() && own.contains(side.usage())) {
					side.usage().join.add(side.name());
					side.usage().correlated |= !own.contains(side == left ? right.usage() : left.usage());
				}
			}
			return;
		}
		wrapped(equals.getLeftExpression(), own, scope);
		wrapped(equals.getRightExpression(), own, scope);
		QueryShapeAnalyzer.Resolved column = left != null ? left : right;
		Expression value = left != null ? equals.getRightExpression() : equals.getLeftExpression();
		if (value instanceof Select subquery) {
			comparedWithSubquery(column, subquery, own, scope);
		}
		if (column != null && own.contains(column.usage())) {
			if (value instanceof Column || value instanceof BinaryExpression moved && query.resolve(moved.getLeftExpression(), scope) instanceof QueryShapeAnalyzer.Resolved outer && !own.contains(outer.usage()) && !QueryShapeAnalyzer.containsColumn(moved.getRightExpression())) {
				column.usage().derivedJoin.add(column.name());
			}
			else if (!QueryShapeAnalyzer.containsColumn(value)) {
				column.usage().equality.add(column.name());
			}
		}
	}

	/** {@code COALESCE(컬럼, 상수) 비교 상수}에서 컬럼이 NULL인 행이 조건을 만족하는지 계산해 둔다. */
	private void nullMatches(BinaryExpression comparison, List<TableUsage> own, List<TableUsage> scope) {
		if (!(comparison.getLeftExpression() instanceof Function function) || function.getParameters() == null
				|| !Set.of("COALESCE", "IFNULL").contains(function.getName().toUpperCase(Locale.ROOT)) || function.getParameters().size() != 2) {
			return;
		}
		QueryShapeAnalyzer.Resolved column = query.resolve(function.getParameters().get(0), scope);
		Integer order = compare(function.getParameters().get(1), comparison.getRightExpression());
		if (column == null || order == null || !own.contains(column.usage())) {
			return;
		}
		column.usage().nullMatches.put(column.name(), switch (comparison.getStringExpression()) {
			case ">" -> order > 0;
			case ">=" -> order >= 0;
			case "<" -> order < 0;
			case "<=" -> order <= 0;
			default -> order == 0;
		});
	}

	private static Integer compare(Object left, Expression right) {
		if (left instanceof StringValue a && right instanceof StringValue b) {
			return a.getValue().compareToIgnoreCase(b.getValue());
		}
		return left instanceof LongValue a && right instanceof LongValue b ? a.getBigIntegerValue().compareTo(b.getBigIntegerValue()) : null;
	}

	/** 문자열 컬럼을 숫자 컬럼(서브쿼리가 돌려주는 것도)과 비교하면 적어 둔다. */
	private void numberCompared(QueryShapeAnalyzer.Resolved column, Expression other, List<TableUsage> own, List<TableUsage> scope) {
		if (column == null || !own.contains(column.usage()) || !TEXTS.contains(type(column))) {
			return;
		}
		QueryShapeAnalyzer.Resolved source = query.resolve(other, scope);
		String converted = "CAST(" + other + " AS CHAR)";
		if (other instanceof ParenthesedSelect subquery && subquery.getSelect() instanceof PlainSelect plain && plain.getSelectItems().size() == 1) {
			QueryShapeAnalyzer inner = new QueryShapeAnalyzer(query.schema);
			inner.visit(plain, scope);
			Expression selected = plain.getSelectItem(0).getExpression();
			source = query.resolve(selected, inner.usages);
			converted = other.toString().replaceFirst(Pattern.quote(selected.toString()), Matcher.quoteReplacement("CAST(" + selected + " AS CHAR)"));
		}
		if (source != null && QueryShapeAnalyzer.NUMBERS.contains(type(source))) {
			column.usage().numberCompared.put(column.name(), new TableUsage.NumberSide(source.usage().alias + "." + source.name(), converted));
		}
	}

	private String type(QueryShapeAnalyzer.Resolved column) {
		return query.schema.get(column.usage().table).columns().get(column.name());
	}

	/** 비교하는 한쪽이 컬럼을 감싼 함수나 연산이면 그 컬럼을 적어 둔다. */
	private void wrapped(Expression side, List<TableUsage> own, List<TableUsage> scope) {
		if (side == null || side instanceof Column || side instanceof Select || side instanceof ParenthesedExpressionList<?> row && row.size() > 1) {
			return;
		}
		side.accept(new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				QueryShapeAnalyzer.Resolved resolved = query.resolve(column, scope);
				if (resolved != null && own.contains(resolved.usage()) && !"json".equals(type(resolved))) {
					resolved.usage().wrapped.computeIfAbsent(resolved.name(), name -> new LinkedHashSet<>()).add(side.toString());
				}
				return null;
			}

			@Override
			public <S> Void visit(ParenthesedSelect select, S context) {
				return null;
			}
		}, null);
	}

	private void range(Expression left, Expression right, List<TableUsage> own, List<TableUsage> scope) {
		wrapped(left, own, scope);
		wrapped(right, own, scope);
		QueryShapeAnalyzer.Resolved column = query.resolve(left, scope);
		Expression value = column == null ? left : right;
		if (column == null) {
			column = query.resolve(right, scope);
		}
		visitSubquery(value, scope);
		// 다른 컬럼과 비교하면 찾을 범위가 정해지지 않는다
		if (column != null && own.contains(column.usage())) {
			(value == null || !QueryShapeAnalyzer.containsColumn(value) ? column.usage().range : column.usage().joinRange).add(column.name());
		}
	}

	private void visitSubquery(Expression value, List<TableUsage> scope) {
		if (value instanceof Select subquery) {
			query.visit(subquery, scope);
		}
	}

	private static boolean isPrefixPattern(Expression pattern) {
		return pattern instanceof StringValue text && !text.getValue().startsWith("%")
				&& !text.getValue().startsWith("_");
	}

}
