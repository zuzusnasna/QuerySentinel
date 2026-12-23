package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;

/** 규칙이 만든, 저장 전의 수정안. ddl과 rewrittenSql은 둘 다 있을 수 있다. */
record Draft(String ruleCode, Type type, String ddl, String rewrittenSql, String cacheGuide, String rationale,
		String expectedImprovement, Long predictedRows) {

	Draft withDdl(String ddl) {
		return new Draft(ruleCode, type, ddl, rewrittenSql, cacheGuide, rationale, expectedImprovement, predictedRows);
	}
}
