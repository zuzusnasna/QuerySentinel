package com.querysentinel.advisor;

import com.querysentinel.measure.PostgresSchema;
import com.querysentinel.measure.TableInfo;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.Multiplication;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;

/**
 * 인덱스를 못 쓰게 만드는 조건을 컬럼이 그대로 드러나는 조건으로 바꾼다.
 * WHERE와 ON에서 AND와 OR로 이어진 자리만 바꾼다. 그 자리에서는 NULL과 거짓이 같은 뜻이다.
 */
class ConditionRewriter {

	private static final List<Function<Condition, String>> COMPARISONS = Stream
		.of(TimeConditions.RULES, NumberConditions.RULES, TextConditions.RULES, LogicConditions.RULES)
		.flatMap(List::stream)
		.toList();

	private final Condition.Columns columns;

	private final List<String> changes = new ArrayList<>();

	/** @param tables 이 SELECT의 FROM에 있는 테이블들. 별칭 → 테이블 */
	ConditionRewriter(Map<String, TableInfo> tables, Map<String, TableInfo> schema) {
		this(tables, schema, Map.of());
	}

	/** @param outer 이 SELECT를 감싼 쿼리의 테이블들 */
	ConditionRewriter(Map<String, TableInfo> tables, Map<String, TableInfo> schema, Map<String, TableInfo> outer) {
		this.columns = new Condition.Columns(tables, schema, outer);
	}

	/** select의 조건을 직접 바꾸고, 바꾼 내용을 설명 목록으로 돌려준다. */
	List<String> rewrite(PlainSelect select) {
		if (select.getWhere() != null) {
			Expression folded = fold(select.getWhere());
			// 모두 참이면 조건을 없애야 하는데, 읽는 양이 같아 그대로 둔다
			if (folded != null && folded != select.getWhere()) {
				changes.add("값만으로 참·거짓이 정해지는 선택 조건 `" + select.getWhere() + "`를 `" + folded + "`로 줄입니다.");
				select.setWhere(folded);
			}
			Expression bounded = bounded(select.getWhere());
			select.setWhere(implied(rewrite(bounded)));
		}
		for (Join join : select.getJoins() == null ? List.<Join>of() : select.getJoins()) {
			if (!join.getOnExpressions().isEmpty()) {
				join.setOnExpressions(join.getOnExpressions().stream().map(this::rewrite).toList());
			}
		}
		return changes;
	}

	/**
	 * {@code a < v OR (a = v AND b < w)} → {@code a <= v AND (...)}. 앞의 식이 참이면 {@code a <= v}도 참이라 덧붙여도 고르는 행이
	 * 같고, 인덱스 범위가 생긴다. 조건 전체가 이 모양일 때만 바꿔 두 번 덧붙이지 않는다.
	 */
	private Expression bounded(Expression where) {
		if (!(Condition.plain(where) instanceof OrExpression or)) {
			return where;
		}
		for (List<Expression> branches : List.of(List.of(or.getLeftExpression(), or.getRightExpression()), List.of(or.getRightExpression(), or.getLeftExpression()))) {
			if (Condition.plain(branches.get(0)) instanceof BinaryExpression range && range.getStringExpression().matches("[<>]")
					&& range.getLeftExpression() instanceof Column column && Condition.isFixed(range.getRightExpression())
					&& Condition.plain(branches.get(1)) instanceof AndExpression and && OrRule.split(and, false).stream().map(Condition::plain).anyMatch(part -> part instanceof EqualsTo equal
							&& equal.getLeftExpression().toString().equals(column.toString()) && equal.getRightExpression().toString().equals(range.getRightExpression().toString()))) {
				Expression bound = parse(column + " " + range.getStringExpression() + "= " + range.getRightExpression());
				changes.add("OR로 이어 인덱스 범위를 정하지 못하는 `" + where + "` 앞에, 그 식이 참이면 항상 참인 `" + bound + "`를 덧붙입니다.");
				return new AndExpression(bound, new ParenthesedExpressionList<>(or));
			}
		}
		return where;
	}

	/**
	 * {@code CONCAT(s, '') = (SELECT ...)}이 참이면 {@code s = (SELECT ...)}도 참이다. 원래 조건은 두고 덧붙여 고르는 행이 같고,
	 * 인덱스로 먼저 좁힌다. 양쪽에 같은 글자를 이어 붙인 {@code CONCAT(s, '|') = CONCAT(x, '|')}도 같다.
	 */
	private Expression implied(Expression where) {
		List<Expression> parts = OrRule.split(where, false);
		Set<String> written = parts.stream().map(each -> Condition.plain(each).toString()).collect(Collectors.toSet());
		Expression result = where;
		for (Expression part : parts) {
			String found = Condition.plain(part) instanceof EqualsTo equal ? impliedEquality(equal) : null;
			if (found == null) {
				found = impliedByText(Condition.plain(part));
			}
			if (found != null && !OrRule.split(parse(found), false).stream().allMatch(each -> written.contains(Condition.plain(each).toString()))) {
				Expression bound = parse(found);
				changes.add("`" + part + "`는 컬럼 인덱스를 쓰지 못합니다. 그 식이 참이면 항상 참인 `" + bound + "`를 덧붙입니다.");
				result = new AndExpression(result instanceof OrExpression ? new ParenthesedExpressionList<>(result) : result, bound);
			}
		}
		return result;
	}

	private String impliedEquality(EqualsTo equal) {
		if (!(equal.getLeftExpression() instanceof net.sf.jsqlparser.expression.Function joined) || !"CONCAT".equalsIgnoreCase(joined.getName())
				|| joined.getParameters() == null || joined.getParameters().size() != 2
				|| !(joined.getParameters().get(0) instanceof Column column) || !columns.isText(column)
				|| !(joined.getParameters().get(1) instanceof StringValue suffix)) {
			return null;
		}
		Expression value = equal.getRightExpression();
		if (!suffix.getValue().isEmpty()) {
			List<Expression> other = Condition.arguments(value, "CONCAT", 2);
			value = !other.isEmpty() && suffix.getValue().equals(Condition.text(other.get(1))) ? other.getFirst() : null;
		}
		// 글자 상수는 다른 규칙이 바꾼다. 두 번 계산해도 같은 값이어야 한다
		if (value == null || Condition.isConstant(value) || !(value instanceof ParenthesedSelect || Condition.isFixed(value))
				|| value.toString().matches("(?is).*\\b(LIMIT|FETCH|OVER|RAND|RANDOM|SYSDATE|UUID)\\b.*")) {
			return null;
		}
		if (!columns.isPostgres()) {
			return column + " = " + value;
		}
		// PostgreSQL의 concat은 NULL을 빈 글자로 읽어 NULL인 행도 같을 수 있다. char는 뒤의 빈칸을 무시하므로 빈칸이 없는 md5만 받는다
		boolean digest = value.toString().matches("(?i)(left\\()?md5\\(.*");
		if ("char".equals(columns.type(column)) && !digest) {
			return null;
		}
		return digest ? column + " = " + value : "(" + column + " = " + value + " OR " + column + " IS NULL)";
	}

	/**
	 * PostgreSQL의 {@code CONCAT(c, '') = 'AB'}, {@code CONCAT(d, '') IN ('2026-03-15')}. 글자가 같으면 값도 같으므로 {@code c = 'AB'}를
	 * 덧붙인다. 날짜는 DateStyle이 ISO일 때만 이 모양의 글자가 나와, 원래 조건을 남기면 어느 설정에서도 고르는 행이 같다.
	 */
	private String impliedByText(Expression part) {
		Expression left = null;
		List<Expression> values = List.of();
		if (part instanceof EqualsTo equal) {
			left = equal.getLeftExpression();
			values = List.of(equal.getRightExpression());
		}
		else if (part instanceof InExpression in && !in.isNot() && in.getRightExpression() instanceof ParenthesedExpressionList<?> list) {
			left = in.getLeftExpression();
			values = List.copyOf(list);
		}
		Expression value = left == null ? null : NumberConditions.emptyJoined(Condition.plain(left));
		if (value == null || !columns.isPostgres() || !values.stream().allMatch(each -> Condition.text(each) != null && !Condition.text(each).isEmpty())) {
			return null;
		}
		boolean dates = values.stream().map(Condition::text).allMatch(text -> text.matches("[1-9]\\d{3}-\\d{2}-\\d{2}") && TimeConditions.moment(text) != null);
		if (value instanceof Column column) {
			if (!columns.isText(column) && !("date".equals(columns.type(column)) && dates)) {
				return null;
			}
			return values.size() == 1 ? column + " = " + values.getFirst()
					: values.stream().map(Expression::toString).collect(Collectors.joining(", ", column + " IN (", ")"));
		}
		// CONCAT(DATE(t), '')는 그날의 범위다
		Expression moment = TimeConditions.day(value);
		if (!(moment instanceof Column) || !columns.isTime(moment) || values.size() != 1 || !dates) {
			return null;
		}
		LocalDate next = LocalDate.parse(Condition.text(values.getFirst())).plusDays(1);
		return next.getYear() > 9999 ? null : "%s >= %s AND %s < '%s'".formatted(moment, values.getFirst(), moment, next);
	}

	/** 값만 보고 정해지는 참·거짓을 AND와 OR에서 뺀다. 전체가 참이면 null, 바꿀 것이 없으면 받은 식 그대로 */
	private static Expression fold(Expression expression) {
		Expression plain = Condition.plain(expression);
		boolean or = plain instanceof OrExpression;
		if (!or && !(plain instanceof AndExpression)) {
			return expression;
		}
		List<Expression> kept = new ArrayList<>();
		boolean changed = false;
		for (Expression part : OrRule.split(plain, or)) {
			Boolean known = known(Condition.plain(part));
			Expression folded = known == null ? fold(part) : part;
			boolean always = Boolean.TRUE.equals(known) || folded == null;
			if (or && always) {
				return null;
			}
			// OR의 거짓 갈래와 AND의 참 조건은 뺀다
			if (or ? Boolean.FALSE.equals(known) : always) {
				changed = true;
				continue;
			}
			changed |= folded != part;
			kept.add(folded);
		}
		if (kept.isEmpty()) {
			return or ? expression : null;
		}
		if (!changed) {
			return expression;
		}
		Expression result = kept.stream().reduce(or ? OrExpression::new : AndExpression::new).orElseThrow();
		return result instanceof OrExpression && plain != expression ? new ParenthesedExpressionList<>(result) : result;
	}

	/** 컬럼 없이 참·거짓이 정해지는 조건. WHERE에서는 NULL이 거짓과 같다. 정해지지 않으면 null */
	private static Boolean known(Expression expression) {
		if (expression instanceof IsNullExpression test) {
			Expression value = Condition.plain(test.getLeftExpression());
			return value instanceof NullValue ? Boolean.valueOf(!test.isNot()) : Condition.isConstant(value) ? Boolean.valueOf(test.isNot()) : null;
		}
		return expression instanceof BinaryExpression comparison && Condition.FLIPPED.containsKey(comparison.getStringExpression())
				&& (comparison.getLeftExpression() instanceof NullValue || comparison.getRightExpression() instanceof NullValue) ? Boolean.FALSE : null;
	}

	private Expression rewrite(Expression expression) {
		if (expression instanceof AndExpression) {
			return conjunction(OrRule.split(expression, false));
		}
		if (expression instanceof OrExpression or) {
			or.setLeftExpression(rewrite(or.getLeftExpression()));
			or.setRightExpression(rewrite(or.getRightExpression()));
			return or;
		}
		if (expression instanceof ParenthesedExpressionList<?> group && group.size() == 1 && !(group.get(0) instanceof Column)) {
			return new ParenthesedExpressionList<>(rewrite(group.get(0)));
		}
		if (expression instanceof NotExpression not && negated(not.getExpression()) instanceof Expression opposite) {
			// 풀 것이 있을 때만 바꾼다. 컬럼만 있는 NOT은 DB가 스스로 뒤집는다
			int before = changes.size();
			Expression rewritten = rewrite(opposite);
			// NOT (a OR b)는 뒤집으면 AND가 되어 인덱스 범위가 된다
			if (changes.size() == before && Condition.plain(not.getExpression()) instanceof OrExpression) {
				return changed(List.of(expression), opposite.toString());
			}
			return changes.size() == before ? expression : rewritten instanceof OrExpression ? new ParenthesedExpressionList<>(rewritten) : rewritten;
		}
		String replaced = replacement(expression);
		return replaced == null ? expression : changed(List.of(expression), replaced);
	}

	private static final Map<String, String> OPPOSITE = Map.of("<", ">=", ">=", "<", ">", "<=", "<=", ">");

	/** NOT을 비교 연산자에 넣은 조건. NULL은 뒤집어도 NULL이라 고르는 행이 같다. 뒤집을 수 없으면 null */
	private static Expression negated(Expression expression) {
		Expression plain = Condition.plain(expression);
		if (plain instanceof NotExpression not) {
			return not.getExpression();
		}
		if (plain instanceof AndExpression || plain instanceof OrExpression) {
			BinaryExpression both = (BinaryExpression) plain;
			Expression left = negated(both.getLeftExpression());
			Expression right = negated(both.getRightExpression());
			if (left == null || right == null) {
				return null;
			}
			return plain instanceof AndExpression ? new ParenthesedExpressionList<>(new OrExpression(left, right)) : new AndExpression(left, right);
		}
		return plain instanceof BinaryExpression comparison && OPPOSITE.containsKey(comparison.getStringExpression())
				? parse(comparison.getLeftExpression() + " " + OPPOSITE.get(comparison.getStringExpression()) + " " + comparison.getRightExpression()) : null;
	}

	private Expression conjunction(List<Expression> conditions) {
		List<Expression> result = new ArrayList<>();
		List<Expression> left = new ArrayList<>(conditions);
		for (TimePartPairs.Merged pair : TimePartPairs.find(conditions, columns)) {
			if (left.containsAll(pair.parts())) {
				left.removeAll(pair.parts());
				result.add(changed(pair.parts(), pair.merged()));
			}
		}
		Set<String> written = conditions.stream().map(Object::toString).collect(Collectors.toCollection(HashSet::new));
		for (Expression each : left) {
			String replaced = each instanceof AndExpression || each instanceof OrExpression || Condition.plain(each) != each ? null : replacement(each);
			// 이미 덧붙여 둔 조건이면 다시 붙이지 않는다
			if (replaced != null && OrRule.split(parse(replaced), false).stream().allMatch(part -> written.contains(part.toString()))) {
				result.add(each);
			}
			else {
				result.add(replaced == null ? rewrite(each) : changed(List.of(each), replaced));
			}
		}
		return result.stream().reduce(AndExpression::new).orElseThrow();
	}

	/** 뜻이 같고 인덱스를 쓸 수 있는 조건. 바꿀 것이 없으면 null */
	private String replacement(Expression expression) {
		String whole = LogicConditions.WHOLE.stream().map(rule -> rule.apply(expression, columns)).filter(Objects::nonNull).findFirst().orElse(null);
		if (whole != null) {
			return whole;
		}
		if (expression instanceof Between between && !between.isNot()) {
			Expression left = Condition.plain(between.getLeftExpression());
			String from = compared(left, ">=", between.getBetweenExpressionStart());
			String to = compared(left, "<=", between.getBetweenExpressionEnd());
			return from == null || to == null ? null : from + " AND " + to;
		}
		if (expression instanceof InExpression in && !in.isNot() && in.getRightExpression() instanceof ParenthesedExpressionList<?> values) {
			return listed(Condition.plain(in.getLeftExpression()), values);
		}
		// 대소문자를 가리지 않는 컬럼은 LOWER, UPPER를 벗겨도 LIKE 결과가 같다
		if (expression instanceof LikeExpression like && like.getLeftExpression() instanceof net.sf.jsqlparser.expression.Function cased
				&& cased.getName().toUpperCase().matches("LOWER|UPPER|LCASE|UCASE") && cased.getParameters() != null && cased.getParameters().size() == 1
				&& Condition.text(like.getRightExpression()) != null && columns.ignoresCase((Expression) cased.getParameters().get(0))) {
			return cased.getParameters().get(0) + like.toString().substring(cased.toString().length());
		}
		if (expression instanceof LikeExpression like) {
			return TextConditions.joinedPrefix(like, columns);
		}
		if (!(expression instanceof BinaryExpression comparison) || !Condition.FLIPPED.containsKey(comparison.getStringExpression())) {
			return null;
		}
		boolean flipped = !QueryShapeAnalyzer.containsColumn(comparison.getLeftExpression()) && QueryShapeAnalyzer.containsColumn(comparison.getRightExpression());
		String operator = comparison.getStringExpression();
		return flipped ? compared(comparison.getRightExpression(), Condition.FLIPPED.get(operator), comparison.getLeftExpression())
				: compared(comparison.getLeftExpression(), operator, comparison.getRightExpression());
	}

	/** 목록의 값마다 따로 바꾼 뒤 다시 묶는다. 하나라도 못 바꾸면 그대로 둔다. */
	private String listed(Expression left, ParenthesedExpressionList<?> values) {
		List<String> each = new ArrayList<>();
		for (Expression value : values) {
			String replaced = compared(left, "=", value);
			if (replaced == null) {
				return null;
			}
			each.add(replaced);
		}
		List<Expression> parsed = each.stream().map(ConditionRewriter::parse).toList();
		boolean equalities = parsed.stream().allMatch(one -> one instanceof BinaryExpression equality && equality.getStringExpression().equals("=")
				&& equality.getLeftExpression().toString().equals(((BinaryExpression) parsed.getFirst()).getLeftExpression().toString()));
		return equalities ? parsed.stream().map(one -> ((BinaryExpression) one).getRightExpression().toString()).distinct()
			.collect(Collectors.joining(", ", ((BinaryExpression) parsed.getFirst()).getLeftExpression() + " IN (", ")"))
				: each.size() == 1 ? each.getFirst() : "(" + String.join(" OR ", each) + ")";
	}

	/** {@code i * 2 + 1 > 20}처럼 여러 겹이면 더 바꿀 것이 없을 때까지 벗긴다. */
	private String compared(Expression left, String operator, Expression right) {
		String once = unwrapped(left, operator, right);
		if (once == null || !(parse(once) instanceof BinaryExpression again) || !Condition.FLIPPED.containsKey(again.getStringExpression())) {
			return once;
		}
		String more = compared(again.getLeftExpression(), again.getStringExpression(), again.getRightExpression());
		return more == null ? once : more;
	}

	private String unwrapped(Expression left, String operator, Expression right) {
		Condition condition = new Condition(Condition.plain(left), operator, Condition.plain(right), columns);
		// 문자 컬럼과 숫자의 비교는 컬럼을 숫자로 읽어 '0123'도 123과 같다. 문자열 비교로 바꾸면 결과가 달라질 수 있다
		if (condition.left() instanceof Column) {
			return null;
		}
		return hasExpressionIndex(condition.left()) ? null
				: COMPARISONS.stream().map(rule -> rule.apply(condition)).filter(Objects::nonNull).findFirst().orElse(null);
	}

	/** PostgreSQL에서 이 식 그대로 만든 인덱스가 있으면 지금도 인덱스를 쓴다. */
	private boolean hasExpressionIndex(Expression left) {
		String text = PostgresSchema.expression(left.toString());
		return columns.tables().values().stream().filter(table -> !table.clustered()).flatMap(table -> table.indexes().stream())
			.map(index -> index.columns().getFirst())
			.anyMatch(first -> first.startsWith("(") && text.equals(first.substring(1, first.lastIndexOf(')'))));
	}

	static Expression parse(String condition) {
		try {
			return CCJSqlParserUtil.parseCondExpression(condition);
		}
		catch (JSQLParserException e) {
			throw new IllegalStateException(condition, e);
		}
	}

	private Expression changed(List<Expression> before, String replaced) {
		Expression after = parse(replaced);
		String original = before.stream().map(Object::toString).collect(Collectors.joining(" AND "));
		boolean counted = Condition.plain(before.getFirst()) instanceof BinaryExpression both && (both.getLeftExpression() instanceof ParenthesedSelect || both.getRightExpression() instanceof ParenthesedSelect);
		changes.add((counted ? "있는지만 보면 되는데 행을 끝까지 세는 `" : cause(Condition.plain(before.getFirst())) + " 때문에 인덱스를 쓸 수 없는 `") + original + "`를 `" + after + "`로 바꿉니다.");
		return after;
	}

	private String cause(Expression before) {
		Expression left = switch (before) {
			case InExpression in -> in.getLeftExpression();
			case Between between -> between.getLeftExpression();
			case BinaryExpression both when !QueryShapeAnalyzer.containsColumn(both.getLeftExpression()) -> both.getRightExpression();
			case BinaryExpression both -> both.getLeftExpression();
			default -> before;
		};
		return switch (Condition.plain(left)) {
			case Column column -> "컬럼을 바꿔 읽는 비교";
			case net.sf.jsqlparser.expression.Function function -> function.getName().toUpperCase(Locale.ROOT) + "() 함수";
			case CastExpression cast when cast.getColDataType() != null && "date".equalsIgnoreCase(cast.getColDataType().getDataType()) -> "DATE() 함수";
			case CastExpression cast -> "형변환";
			case Addition sum -> "컬럼에 대한 산술 연산";
			case Subtraction difference -> "컬럼에 대한 산술 연산";
			case Multiplication product -> "컬럼에 대한 산술 연산";
			case Division division -> "컬럼에 대한 산술 연산";
			default -> "컬럼을 감싼 식";
		};
	}

}
