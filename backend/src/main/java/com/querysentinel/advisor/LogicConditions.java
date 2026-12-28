package com.querysentinel.advisor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import com.querysentinel.measure.TableInfo;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.RegExpMatchOperator;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** NULL 처리, IF와 CASE, 참·거짓 비교, 검색 패턴처럼 조건의 뜻만 남기면 인덱스를 쓸 수 있는 식. */
final class LogicConditions {

	/** 비교 연산자가 있는 조건 */
	static final List<Function<Condition, String>> RULES = List.of(LogicConditions::defaultForNull, LogicConditions::firstOfTwoColumns, LogicConditions::nullForValue,
			LogicConditions::choice, LogicConditions::truth, LogicConditions::nullTest, LogicConditions::countToExist, LogicConditions::rowOrder);

	/** 비교 연산자가 없거나 다른 꼴인 조건 */
	static final List<BiFunction<Expression, Condition.Columns, String>> WHOLE = List.of(LogicConditions::isTrue, LogicConditions::nullOrValue, LogicConditions::sameAsConstant,
			LogicConditions::optionalValue, LogicConditions::functionAsCondition, LogicConditions::pattern, LogicConditions::postgresPattern, LogicConditions::caseless, LogicConditions::timePattern,
			LogicConditions::numberPattern);

	/** 앞에서부터 글자 그대로 맞아야 하는 부분 */
	private static final Pattern ANCHORED = Pattern.compile("\\^([A-Za-z0-9가-힣 _:/@#-]+)(.*)");

	private LogicConditions() {
	}

	/** {@code COALESCE(c, 0) = 0} → {@code (c = 0 OR c IS NULL)}, {@code COALESCE(c, 0) > 5} → {@code c > 5} */
	private static String defaultForNull(Condition condition) {
		List<Expression> arguments = Stream.of("COALESCE", "IFNULL").map(name -> condition.arguments(name, 2)).filter(each -> !each.isEmpty()).findFirst().orElse(List.of());
		List<Expression> choice = condition.arguments("IF", 3);
		if (arguments.isEmpty() && !choice.isEmpty() && choice.get(0) instanceof IsNullExpression missing && !missing.isNot()
				&& missing.getLeftExpression().toString().equals(choice.get(2).toString())) {
			arguments = List.of(choice.get(2), choice.get(1));
		}
		if (arguments.isEmpty() && condition.left() instanceof CaseExpression each && each.getSwitchExpression() == null && each.getWhenClauses().size() == 1
				&& each.getWhenClauses().getFirst().getWhenExpression() instanceof IsNullExpression missing && !missing.isNot() && each.getElseExpression() != null
				&& missing.getLeftExpression().toString().equals(each.getElseExpression().toString())) {
			arguments = List.of(each.getElseExpression(), each.getWhenClauses().getFirst().getThenExpression());
		}
		if (arguments.isEmpty() || !(arguments.get(0) instanceof Column column)) {
			return null;
		}
		String missing = Condition.text(arguments.get(1));
		// MySQL은 datetime과 날짜 글자를 COALESCE하면 글자로 비교한다. 값이 있는 행은 시각이 붙어 같을 수 없다
		if (!condition.columns().isPostgres() && condition.isEquality() && missing != null && missing.matches("\\d{4}-\\d{2}-\\d{2}") && missing.equals(condition.text())
				&& condition.columns().isTime(column) && !"date".equals(condition.columns().type(column))) {
			return column + " IS NULL";
		}
		Boolean matches = compare(condition, column, arguments.get(1));
		String same = "%s %s %s".formatted(column, condition.operator(), condition.right());
		return matches == null ? null : matches ? "(" + same + " OR " + column + " IS NULL)" : same;
	}

	/** 상수끼리의 비교 결과. DB마다 다르게 볼 수 있으면 null */
	private static Boolean compare(Condition condition, Column column, Expression replacement) {
		Long number = Condition.number(replacement);
		if (number != null && condition.number() != null) {
			boolean numeric = condition.columns().isInteger(column) || "decimal".equals(condition.columns().type(column));
			return numeric ? Boolean.valueOf(holds(number.compareTo(condition.number()), condition.operator())) : null;
		}
		// date 'x'처럼 타입을 적은 날짜는 date 컬럼에서만 글자 상수와 같다
		String text = replacement instanceof DateTimeLiteralExpression typed && "date".equals(condition.columns().type(column))
				&& typed.getType() == DateTimeLiteralExpression.DateTime.DATE ? typed.getValue().replace("'", "") : Condition.text(replacement);
		String other = condition.text();
		if (text == null || other == null) {
			return null;
		}
		if (condition.columns().isTime(column)) {
			// MySQL은 날짜와 글자를 섞으면 글자로 비교하므로, 시각이 붙어도 결과가 같은 비교만 바꾼다
			boolean same = condition.columns().isPostgres() || "date".equals(condition.columns().type(column)) && other.length() == 10
					|| condition.operator().equals(">=") || condition.operator().equals("<");
			var from = TimeConditions.moment(text);
			var to = TimeConditions.moment(other);
			return same && from != null && to != null ? Boolean.valueOf(holds(from.compareTo(to), condition.operator())) : null;
		}
		boolean comparable = condition.isEquality() && TextConditions.isSearchable(condition, column) && (text.isEmpty() || TextConditions.isSafe(text)) && TextConditions.isSafe(other)
				&& (text + other).chars().allMatch(letter -> letter < 128);
		return !comparable || !text.equals(other) && text.equalsIgnoreCase(other) ? null : Boolean.valueOf(text.equals(other));
	}

	private static boolean holds(int compared, String operator) {
		return switch (operator) {
			case "=" -> compared == 0;
			case "<" -> compared < 0;
			case "<=" -> compared <= 0;
			case ">" -> compared > 0;
			default -> compared >= 0;
		};
	}

	/** {@code COALESCE(a, b) = 5} → {@code (a = 5 OR (a IS NULL AND b = 5))} */
	private static String firstOfTwoColumns(Condition condition) {
		List<Expression> arguments = condition.arguments("COALESCE", 2).isEmpty() ? condition.arguments("IFNULL", 2) : condition.arguments("COALESCE", 2);
		boolean usable = !arguments.isEmpty() && Condition.isConstant(condition.right()) && arguments.stream().allMatch(Column.class::isInstance)
				&& condition.columns().type(arguments.get(0)).equals(condition.columns().type(arguments.get(1)))
				&& (condition.number() != null ? condition.columns().isInteger(arguments.get(0))
						: condition.columns().isTime(arguments.get(0)) ? condition.text() != null && condition.text().matches("\\d{4}-\\d{2}-\\d{2}( \\d{2}:\\d{2}:\\d{2})?")
								: TextConditions.isSearchable(condition, arguments.get(0)) && condition.isEquality());
		String compared = " " + condition.operator() + " " + condition.right();
		return usable ? "(%s%s OR (%s IS NULL AND %s%s))".formatted(arguments.get(0), compared, arguments.get(0), arguments.get(1), compared) : null;
	}

	/** {@code NULLIF(c, '') = 'x'} → {@code c = 'x'} */
	private static String nullForValue(Condition condition) {
		List<Expression> arguments = condition.arguments("NULLIF", 2);
		if (arguments.isEmpty() || !(arguments.get(0) instanceof Column column)) {
			return null;
		}
		if (!condition.isEquality()) {
			return outside(condition, column, arguments.get(1)) ? "%s %s %s".formatted(column, condition.operator(), condition.right()) : null;
		}
		Boolean same = compare(condition, column, arguments.get(1));
		return Boolean.FALSE.equals(same) ? column + " = " + condition.right() : null;
	}

	/** 날짜 컬럼에서 NULL로 바꾸는 값이 비교 범위 밖이면, 바꾸지 않아도 고르는 행이 같다. */
	private static boolean outside(Condition condition, Column column, Expression sentinel) {
		LocalDateTime hidden = TimeConditions.moment(dated(sentinel));
		LocalDateTime bound = TimeConditions.moment(dated(condition.right()));
		if (hidden == null || bound == null || !condition.columns().isTime(column)) {
			return false;
		}
		return switch (condition.operator()) {
			case ">" -> !hidden.isAfter(bound);
			case ">=" -> hidden.isBefore(bound);
			case "<" -> !hidden.isBefore(bound);
			default -> hidden.isAfter(bound);
		};
	}

	private static String dated(Expression expression) {
		String literal = TimeConditions.dateLiteral(expression);
		return literal != null ? literal : Condition.text(expression);
	}

	/** {@code IF(조건, 1, 0) = 1}, {@code CASE WHEN 조건 THEN 1 ELSE 0 END = 1}, {@code CASE c WHEN 'a' THEN 1 END = 1} → 조건 */
	private static String choice(Condition condition) {
		List<Expression> choice = condition.arguments("IF", 3);
		if (!condition.isEquality() || !Condition.isConstant(condition.right())) {
			return null;
		}
		if (!choice.isEmpty()) {
			return isSame(choice.get(1), condition.right()) && isDifferent(choice.get(2), condition.right()) ? grouped(choice.get(0)) : null;
		}
		if (!(condition.left() instanceof CaseExpression each)) {
			return null;
		}
		Expression subject = each.getSwitchExpression();
		List<String> earlier = new ArrayList<>();
		String found = null;
		for (var when : each.getWhenClauses()) {
			Expression test = when.getWhenExpression();
			String text = subject == null ? test.toString() : subject + " = " + test;
			if (subject != null && !(subject instanceof Column && Condition.isConstant(test))) {
				return null;
			}
			if (found == null && isSame(when.getThenExpression(), condition.right())) {
				found = subject == null ? grouped(test) : text;
			}
			else if (!isDifferent(when.getThenExpression(), condition.right())) {
				return null;
			}
			else if (found == null) {
				earlier.add("(" + text + ") IS NOT TRUE");
			}
		}
		boolean last = each.getElseExpression() == null || isDifferent(each.getElseExpression(), condition.right());
		return found == null || !last ? null : Stream.concat(Stream.of(found), earlier.stream()).reduce((a, b) -> a + " AND " + b).orElse(null);
	}

	private static boolean isSame(Expression value, Expression expected) {
		return Condition.isConstant(value) && value.toString().equals(expected.toString());
	}

	private static boolean isDifferent(Expression value, Expression expected) {
		return value instanceof NullValue || Condition.number(value) != null && Condition.number(expected) != null && !Condition.number(value).equals(Condition.number(expected))
				|| TextConditions.isSafe(Condition.text(value)) && TextConditions.isSafe(Condition.text(expected)) && !Condition.text(value).equalsIgnoreCase(Condition.text(expected))
						&& (Condition.text(value) + Condition.text(expected)).chars().allMatch(letter -> letter < 128);
	}

	private static String grouped(Expression condition) {
		return Condition.plain(condition) instanceof OrExpression ? "(" + Condition.plain(condition) + ")" : condition.toString();
	}

	/** {@code (c = 5) = 1}. PostgreSQL에서는 참·거짓을 숫자와 비교할 수 없다. */
	private static String truth(Condition condition) {
		return condition.isEquality() && Long.valueOf(1).equals(condition.number()) && !condition.columns().isPostgres() && isComparison(condition.left()) ? grouped(condition.left()) : null;
	}

	private static boolean isComparison(Expression expression) {
		return expression instanceof BinaryExpression comparison && (Condition.FLIPPED.containsKey(comparison.getStringExpression()) || expression instanceof AndExpression
				|| expression instanceof OrExpression || expression instanceof LikeExpression);
	}

	private static String nullTest(Condition condition) {
		List<Expression> arguments = condition.arguments("ISNULL", 1);
		return arguments.isEmpty() || !condition.isEquality() || condition.number() == null || condition.number() > 1 || condition.number() < 0 ? null
				: arguments.getFirst() + (condition.number() == 1 ? " IS NULL" : " IS NOT NULL");
	}

	/** {@code (SELECT COUNT(*) FROM t WHERE ...) > 0} → {@code EXISTS (SELECT 1 FROM t WHERE ...)} */
	private static String countToExist(Condition condition) {
		if (!(condition.left() instanceof ParenthesedSelect counted) || !(counted.getSelect() instanceof PlainSelect inner) || inner.getGroupBy() != null || inner.getHaving() != null
				|| inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getDistinct() != null || inner.getFromItem() == null
				|| inner.getWithItemsList() != null || inner.getSelectItems().size() != 1 || !(inner.getSelectItems().getFirst().getExpression() instanceof net.sf.jsqlparser.expression.Function count)
				|| !"COUNT".equalsIgnoreCase(count.getName()) || count.isDistinct() || count.getParameters() == null || count.getParameters().size() != 1
				|| !(count.getParameters().get(0) instanceof AllColumns || count.getParameters().get(0) instanceof LongValue
						|| countsOnlyKey(inner, count.getParameters().get(0), condition.columns()))) {
			return null;
		}
		String exists = switch (condition.operator() + condition.right()) {
			case ">0", ">=1" -> "EXISTS ";
			case "=0", "<1", "<=0" -> "NOT EXISTS ";
			default -> null;
		};
		String select = inner.toString();
		return exists == null ? null : exists + "(" + select.replaceFirst("(?i)COUNT\\s*\\([^()]*\\)", "1") + ")";
	}

	/** 테이블 하나의 기본 키는 NULL이 없어, 세는 것은 행을 세는 것과 같다 */
	private static boolean countsOnlyKey(PlainSelect inner, Expression counted, Condition.Columns columns) {
		if (inner.getJoins() != null || !(inner.getFromItem() instanceof Table table) || !(counted instanceof Column column)) {
			return false;
		}
		TableInfo info = columns.schema().get(QueryShapeAnalyzer.clean(table.getName()));
		String qualifier = column.getTable() == null || column.getTable().getName() == null ? null : QueryShapeAnalyzer.clean(column.getTable().getName());
		return info != null && (qualifier == null || qualifier.equals(RelationRule.alias(table)))
				&& RelationRule.primaryKey(info).equals(List.of(QueryShapeAnalyzer.clean(column.getColumnName())));
	}

	/** MySQL은 {@code (a, b) > (1, 2)}로 인덱스 범위를 찾지 못한다. */
	private static String rowOrder(Condition condition) {
		if (condition.columns().isPostgres() || condition.isEquality() || !(condition.left() instanceof ParenthesedExpressionList<?> names) || names.size() != 2
				|| !(condition.right() instanceof ParenthesedExpressionList<?> values) || values.size() != 2 || !names.stream().allMatch(Column.class::isInstance)
				|| !values.stream().allMatch(each -> Condition.isFixed((Expression) each))) {
			return null;
		}
		String strict = condition.operator().substring(0, 1);
		return "%s %s= %s AND (%s %s %s OR (%s = %s AND %s %s %s))".formatted(names.get(0), strict, values.get(0), names.get(0), strict, values.get(0), names.get(0), values.get(0),
				names.get(1), condition.operator(), values.get(1));
	}

	private static String isTrue(Expression expression, Condition.Columns columns) {
		return expression instanceof IsBooleanExpression test && test.isTrue() && !test.isNot() && isComparison(Condition.plain(test.getLeftExpression()))
				? grouped(Condition.plain(test.getLeftExpression())) : null;
	}

	/** {@code NULLIF(c, '') IS NULL} → {@code (c IS NULL OR c = '')} */
	private static String nullOrValue(Expression expression, Condition.Columns columns) {
		List<Expression> arguments = expression instanceof IsNullExpression missing && !missing.isNot() ? Condition.arguments(Condition.plain(missing.getLeftExpression()), "NULLIF", 2) : List.of();
		return !arguments.isEmpty() && arguments.get(0) instanceof Column && Condition.isConstant(arguments.get(1))
				&& (Condition.text(arguments.get(1)) == null ? columns.isInteger(arguments.get(0)) : columns.isText(arguments.get(0)))
						? "(%s IS NULL OR %s = %s)".formatted(arguments.get(0), arguments.get(0), arguments.get(1)) : null;
	}

	/** 검색 값이 없으면 컬럼 자신과 비교하게 만든 선택 조건. {@code c = COALESCE(5, c)} → {@code c = 5}, {@code c = COALESCE(NULL, c)} → {@code c IS NOT NULL} */
	private static String optionalValue(Expression expression, Condition.Columns columns) {
		if (!(expression instanceof BinaryExpression comparison) || !comparison.getStringExpression().equals("=")) {
			return null;
		}
		boolean left = comparison.getLeftExpression() instanceof Column;
		Expression column = left ? comparison.getLeftExpression() : comparison.getRightExpression();
		Expression other = Condition.plain(left ? comparison.getRightExpression() : comparison.getLeftExpression());
		List<Expression> arguments = Condition.arguments(other, "COALESCE", 2).isEmpty() ? Condition.arguments(other, "IFNULL", 2) : Condition.arguments(other, "COALESCE", 2);
		if (!(column instanceof Column) || arguments.isEmpty() || !arguments.get(1).toString().equals(column.toString())) {
			return null;
		}
		Expression value = arguments.get(0);
		if (value instanceof NullValue) {
			return column + " IS NOT NULL";
		}
		boolean fits = Condition.number(value) != null ? columns.isInteger(column) : TextConditions.isSearchable(columns, column) && TextConditions.isSafe(Condition.text(value));
		return fits ? column + " = " + value : null;
	}

	/** PostgreSQL은 IS NOT DISTINCT FROM으로 인덱스를 찾지 않는다. */
	private static String sameAsConstant(Expression expression, Condition.Columns columns) {
		if (!(expression instanceof IsDistinctExpression same) || !same.getStringExpression().toUpperCase().contains("NOT") || !(same.getLeftExpression() instanceof Column)) {
			return null;
		}
		return same.getRightExpression() instanceof NullValue ? same.getLeftExpression() + " IS NULL"
				: Condition.isConstant(same.getRightExpression()) ? same.getLeftExpression() + " = " + same.getRightExpression() : null;
	}

	/** 비교 없이 쓴 함수 */
	private static String functionAsCondition(Expression expression, Condition.Columns columns) {
		List<Expression> missing = Condition.arguments(expression, "ISNULL", 1);
		if (!missing.isEmpty()) {
			return missing.getFirst() + " IS NULL";
		}
		List<Expression> prefix = Condition.arguments(expression, "STARTS_WITH", 2);
		if (!prefix.isEmpty() && TextConditions.isSearchable(columns, prefix.get(0)) && TextConditions.isSafe(Condition.text(prefix.get(1)))) {
			return prefix.get(0) + " LIKE '" + TextConditions.escaped(Condition.text(prefix.get(1))) + "%'";
		}
		return Condition.arguments(expression, "FIND_IN_SET", 2).isEmpty() || columns.isPostgres() ? null
				: TextConditions.RULES.stream().map(rule -> rule.apply(new Condition(expression, ">", new LongValue(0), columns))).filter(Objects::nonNull).findFirst().orElse(null);
	}

	/** {@code c REGEXP '^AB[0-9]+$'} → {@code c LIKE 'AB%' AND c REGEXP '^AB[0-9]+$'} */
	private static String pattern(Expression expression, Condition.Columns columns) {
		return expression instanceof LikeExpression like && !like.isNot() && like.getLikeKeyWord().name().matches("REGEXP|RLIKE") && !columns.isPostgres()
				? anchored(like, like.getLeftExpression(), Condition.text(like.getRightExpression()), columns) : null;
	}

	private static String postgresPattern(Expression expression, Condition.Columns columns) {
		if (!(expression instanceof RegExpMatchOperator match)) {
			return null;
		}
		String text = Condition.text(match.getRightExpression());
		boolean caseless = match.getStringExpression().strip().equals("~*");
		return !caseless && !match.getStringExpression().strip().equals("~") || text == null || caseless && !TextConditions.hasNoLetters(prefix(text)) ? null
				: anchored(expression, match.getLeftExpression(), text, columns);
	}

	private static String anchored(Expression whole, Expression column, String text, Condition.Columns columns) {
		String prefix = text == null || !TextConditions.isSearchable(columns, column) ? "" : prefix(text);
		if (!TextConditions.isSafe(prefix)) {
			return null;
		}
		String like = column + " LIKE '" + TextConditions.escaped(prefix) + "%'";
		return text.equals("^" + prefix) ? like : like + " AND " + whole;
	}

	/** 정규식이 꼭 요구하는 앞 글자. 없으면 빈 문자열 */
	private static String prefix(String regex) {
		Matcher anchored = ANCHORED.matcher(regex);
		if (!anchored.matches() || regex.contains("|")) {
			return "";
		}
		boolean optional = anchored.group(2).matches("(?s)[?*{].*");
		return (optional ? anchored.group(1).substring(0, anchored.group(1).length() - 1) : anchored.group(1)).stripTrailing();
	}

	/** 숫자와 기호뿐인 ILIKE는 LIKE와 같다. */
	private static String caseless(Expression expression, Condition.Columns columns) {
		return expression instanceof LikeExpression like && !like.isNot() && like.getLikeKeyWord().name().equals("ILIKE") && like.getEscape() == null
				&& Condition.text(like.getRightExpression()) instanceof String text && text.matches("[0-9.:+-]+%?") && TextConditions.isSearchable(columns, like.getLeftExpression())
						? "%s LIKE %s".formatted(like.getLeftExpression(), like.getRightExpression()) : null;
	}

	/** {@code created_at LIKE '2026-03%'}. 날짜를 글자로 바꿔 검색하므로 인덱스를 쓰지 못한다. */
	private static String timePattern(Expression expression, Condition.Columns columns) {
		if (!(expression instanceof LikeExpression like) || like.isNot() || !like.getLikeKeyWord().name().equals("LIKE")) {
			return null;
		}
		Expression shown = TimeConditions.shown(like.getLeftExpression(), columns);
		Expression column = shown != null ? shown : like.getLeftExpression();
		if (!columns.isTime(column) || !(Condition.text(like.getRightExpression()) instanceof String text) || !text.matches("[^%_]+[-: ]?%")) {
			return null;
		}
		String prefix = text.replaceFirst("[-: ]?%$", "");
		TimeConditions.Period period = TimeConditions.written(prefix);
		if (period == null) {
			period = TimeConditions.tensOfDays(prefix);
		}
		boolean date = "date".equals(columns.type(column));
		return period == null || date && text.length() > 11 ? null
				: TimeConditions.range(new Condition(column, "=", new StringValue(text), columns), column, period);
	}

	/** {@code id LIKE '123'}. 숫자를 글자로 바꿔 비교한다. */
	private static String numberPattern(Expression expression, Condition.Columns columns) {
		return expression instanceof LikeExpression like && !like.isNot() && like.getLikeKeyWord().name().equals("LIKE") && !columns.isPostgres() && columns.isInteger(like.getLeftExpression())
				&& NumberConditions.isWholeNumber(Condition.text(like.getRightExpression())) ? like.getLeftExpression() + " = " + Condition.text(like.getRightExpression()) : null;
	}

}
