package com.querysentinel.advisor;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import com.querysentinel.measure.TableInfo;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;

/** 인덱스를 못 쓰는 조건을, 뜻이 똑같고 컬럼이 그대로 드러나는 조건으로 바꿔 알려 주는 힌트. 모델은 날짜 계산과 경계를 자주 틀린다. */
final class LlmExactHints {

	private LlmExactHints() {
	}

	static void add(Expression where, Set<String> hints) {
		for (Expression each : Condition.conjuncts(where)) {
			if (chosen(each) instanceof Expression condition) {
				hints.add(sentence(each, condition instanceof OrExpression ? "(" + condition + ")" : condition.toString(), "condition"));
			}
			else if (MysqlEquivalents.same(each) instanceof String same) {
				hints.add(sentence(each, same, each instanceof LikeExpression ? "pattern" : "date"));
			}
		}
	}

	static void addPostgres(Expression where, Map<String, TableInfo> schema, Set<String> hints) {
		for (Expression each : Condition.conjuncts(where)) {
			if (PostgresEquivalents.same(each, schema) instanceof String same) {
				hints.add(sentence(each, same, "date"));
			}
		}
	}

	/** {@code CASE WHEN 조건 THEN a ELSE b END = a}는 조건 그 자체다. 조건이 NULL이어도 둘 다 그 행을 뺀다. */
	private static Expression chosen(Expression where) {
		if (!(where instanceof EqualsTo equals)) {
			return null;
		}
		Expression left = equals.getLeftExpression() instanceof ParenthesedExpressionList<?> group && group.size() == 1 ? group.get(0) : equals.getLeftExpression();
		if (!(left instanceof CaseExpression choice) || choice.getSwitchExpression() != null || choice.getWhenClauses().size() != 1) {
			return null;
		}
		Expression then = choice.getWhenClauses().getFirst().getThenExpression();
		Expression other = choice.getElseExpression();
		boolean constants = Stream.of(then, equals.getRightExpression(), other == null ? then : other)
			.allMatch(value -> value instanceof StringValue || value instanceof LongValue);
		return constants && then.toString().equals(equals.getRightExpression().toString()) && (other == null || then.getClass() == other.getClass() && !then.toString().equalsIgnoreCase(other.toString()))
				? choice.getWhenClauses().getFirst().getWhenExpression() : null;
	}

	static String sentence(Expression condition, String same, String part) {
		return "The condition %s is exactly the same as %s. REWRITE it to that, copied as it is, and keep everything else; do not work out the %s yourself."
			.formatted(condition, same, part);
	}

}
