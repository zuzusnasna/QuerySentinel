package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;

import net.sf.jsqlparser.expression.Expression;
import org.junit.jupiter.api.Test;

class ConditionTests {

	@Test
	void conjunctsAreSplitThroughParenthesesInWrittenOrder() {
		Expression where = ConditionRewriter.parse("(a = 1 AND ((b = 2) AND (c = 3 OR d = 4))) AND (e) = 5");

		assertThat(Condition.conjuncts(where)).map(Object::toString).containsExactly("a = 1", "b = 2", "c = 3 OR d = 4", "(e) = 5");
		assertThat(Condition.conjuncts(null)).isEmpty();
	}

}
