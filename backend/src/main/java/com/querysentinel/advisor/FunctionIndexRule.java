package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * 컬럼을 함수로 감싼 조건을 재작성으로 풀 수 없으면, 그 식 그대로 인덱스를 만드는 안을 낸다. 효과는 샌드박스 실측이 정한다.
 * shortcut: 맨 바깥(UNION이면 갈래마다) WHERE의 AND 조건 하나와 식 하나짜리 인덱스만 본다. 다른 컬럼과 묶은 인덱스가 필요해지면 넓힌다.
 */
final class FunctionIndexRule {

	static final String CODE = "FUNCTION_INDEX";

	private static final Set<String> TEXT_FUNCTIONS = Set.of("lower", "upper", "trim");

	private static final Set<String> DATE_PARTS = Set.of("year", "month", "day", "quarter");

	private record Wrapped(String function, Column column, Expression expression) {
	}

	private FunctionIndexRule() {
	}

	static Optional<Draft> advise(AdvisorInput input, Optional<Draft> rewrite, List<TableUsage> usages) {
		Select parsed = SelectParser.parse(input.sql()).select();
		List<Select> branches = parsed instanceof SetOperationList union ? union.getSelects() : List.of(parsed);
		return branches.stream()
			.flatMap(branch -> branch instanceof PlainSelect select && select.getWhere() != null ? conditions(select.getWhere()).stream() : Stream.empty())
			.map(condition -> wrapped(Condition.plain(condition)))
			.flatMap(Optional::stream)
			// 재작성이 이 식을 없앴으면 보통 인덱스를 쓸 수 있다
			.filter(found -> rewrite.map(Draft::rewrittenSql).map(sql -> sql.contains(found.expression().toString())).orElse(true))
			.map(found -> draft(input, usages, found))
			.flatMap(Optional::stream)
			.findFirst();
	}

	private static List<Expression> conditions(Expression where) {
		return where instanceof AndExpression and ? OrRule.split(and, false) : List.of(where);
	}

	/** 행마다 달라지지 않아 인덱스로 찾을 수 있는 값. 바깥 컬럼을 쓰는 서브쿼리면 실측에서 효과가 없어 걸러진다. */
	private static boolean isSearched(Expression value) {
		return Condition.isFixed(value) || value.toString().matches("(?is).*\\bSELECT\\b.*") && !value.toString().matches("(?is).*\\b(RAND|RANDOM|SYSDATE|UUID)\\(.*");
	}

	/** {@code 함수(컬럼)}을 고정된 값과 =, 범위, IN, 앞이 고정된 LIKE로 비교하는 조건 */
	private static Optional<Wrapped> wrapped(Expression condition) {
		if (condition instanceof ComparisonOperator comparison && comparison.getStringExpression().matches("=|[<>]=?")
				&& isSearched(comparison.getRightExpression())) {
			return call(Condition.plain(comparison.getLeftExpression()));
		}
		if (condition instanceof InExpression in && !in.isNot() && isSearched(in.getRightExpression())) {
			return call(Condition.plain(in.getLeftExpression()));
		}
		if (condition instanceof Between between && !between.isNot() && Condition.isFixed(between.getBetweenExpressionStart())
				&& Condition.isFixed(between.getBetweenExpressionEnd())) {
			return call(Condition.plain(between.getLeftExpression()));
		}
		if (condition instanceof LikeExpression like && !like.isNot() && Condition.text(like.getRightExpression()) instanceof String pattern
				&& !pattern.startsWith("%") && !pattern.startsWith("_")) {
			return call(Condition.plain(like.getLeftExpression()));
		}
		return Optional.empty();
	}

	private static Optional<Wrapped> call(Expression expression) {
		String name = null;
		Expression argument = null;
		if (expression instanceof Function function && function.getParameters() != null) {
			name = function.getName().toLowerCase(Locale.ROOT).replace("dayofmonth", "day");
			List<? extends Expression> arguments = function.getParameters();
			boolean constants = arguments.stream().skip(1).allMatch(each -> Condition.text(each) != null || Condition.number(each) != null);
			boolean allowed = switch (arguments.size()) {
				case 1 -> TEXT_FUNCTIONS.contains(name) || DATE_PARTS.contains(name) || name.equals("date");
				case 2 -> Set.of("ltrim", "rtrim", "concat", "left", "right", "substr", "substring").contains(name);
				// 지우는 REPLACE만: 늘어난 식이 인덱스 길이를 넘으면 INSERT가 실패한다
				case 3 -> name.equals("replace") && "".equals(Condition.text(arguments.get(2))) || name.equals("substr") || name.equals("substring");
				default -> false;
			};
			argument = constants && allowed ? arguments.get(0) : null;
		}
		else if (expression instanceof TrimFunction trim) {
			name = "trim";
			argument = trim.getFromExpression() == null ? trim.getExpression() : Condition.text(trim.getExpression()) == null ? null : trim.getFromExpression();
		}
		else if (expression instanceof ExtractExpression extract && extract.getName() != null) {
			name = extract.getName().toLowerCase(Locale.ROOT);
			argument = DATE_PARTS.contains(name) ? extract.getExpression() : null;
		}
		return argument instanceof Column column ? Optional.of(new Wrapped(name, column, expression)) : Optional.empty();
	}

	private static Optional<Draft> draft(AdvisorInput input, List<TableUsage> usages, Wrapped found) {
		String qualifier = found.column().getTable() == null || found.column().getTable().getName() == null ? null
				: QueryShapeAnalyzer.clean(found.column().getTable().getName());
		List<TableUsage> matching = usages.stream().filter(usage -> qualifier == null || usage.alias.equalsIgnoreCase(qualifier)).toList();
		// UNION의 갈래들은 같은 테이블을 여러 번 읽는다
		if (matching.isEmpty() || matching.stream().map(usage -> usage.table).distinct().count() != 1) {
			return Optional.empty();
		}
		TableUsage usage = matching.getFirst();
		TableInfo table = input.schema().get(usage.table);
		// 이미 인덱스로 좁혀 읽는 테이블에는 내지 않는다
		// 조인에서는 키로 한 행씩 찾는 테이블도, 이 조건의 인덱스가 있으면 먼저 읽을 수 있다
		if (table == null || IndexRule.planRow(input.current().getPlan(), usage.alias).filter(IndexRule::needsIndex).isEmpty()
				&& (usages.size() < 2 || input.current().getPlan().stream().noneMatch(IndexRule::needsIndex))) {
			return Optional.empty();
		}
		String column = QueryShapeAnalyzer.clean(found.column().getColumnName());
		String type = table.columns().get(column);
		// MySQL의 TIMESTAMP는 세션 시간대에 따라 값이 달라진다. TEXT는 함수 인덱스를 만들 수 없다
		Set<String> types = !DATE_PARTS.contains(found.function()) && !found.function().equals("date") ? Set.of("char", "varchar")
				: table.clustered() ? Set.of("date", "datetime") : Set.of("date", "timestamp");
		// PostgreSQL의 concat은 인덱스에 넣을 수 있는 함수(IMMUTABLE)가 아니다
		if (type == null || !types.contains(type) || !table.clustered() && found.function().equals("concat")) {
			return Optional.empty();
		}
		// 식을 쿼리에 쓴 그대로 두고 컬럼 이름만 별칭 없는 것으로 바꾼다
		boolean single = found.expression() instanceof Function function && function.getParameters().size() == 1
				|| found.expression() instanceof TrimFunction trim && trim.getFromExpression() == null;
		String expression = found.expression() instanceof ExtractExpression
				? "EXTRACT(" + found.function().toUpperCase(Locale.ROOT) + " FROM `" + column + "`)"
				: single ? found.function() + "(`" + column + "`)" : found.expression().toString().replaceFirst("(?<![\\w.`'])" + Pattern.quote(found.column().toString()) + "(?![\\w`'])", "`" + column + "`");
		String ddl = IndexDdl.createOnExpression(table, found.function(), column, expression);
		if (!SuggestionGuard.isFunctionIndex(ddl)) {
			return Optional.empty();
		}
		return Optional.of(new Draft(CODE, Type.INDEX, ddl, null, null,
				"`" + found.expression() + "`는 컬럼 인덱스를 쓰지 못하고, 뜻을 바꾸지 않고 풀어 쓸 방법이 없습니다. 식 그대로 인덱스를 만듭니다. "
						+ "행을 넣거나 고칠 때마다 식을 계산해 저장하므로 쓰기 비용이 늘어납니다. MySQL은 8.0.13 이상이어야 합니다.",
				RowPrediction.describe(input, null), null));
	}

}
