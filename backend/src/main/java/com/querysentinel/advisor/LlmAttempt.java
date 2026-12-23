package com.querysentinel.advisor;

import com.querysentinel.measure.Measurement;
import java.util.Locale;

/** 쓸 수 없던 답과, 다시 물을 때 알려 줄 이유 */
public record LlmAttempt(String content, String feedback) {

	private static final String AGAIN = "\nPropose a DIFFERENT fix as JSON. Do not repeat a statement you already gave. If a diagnosis hint gives an exact condition or clause, copy it unchanged. A rewrite must keep every join and condition of the original query.";

	private static final String SYNTAX = " The statement must be exactly CREATE INDEX name ON table (column, ...) or one SELECT.";

	/**
	 * @param problem 쓸 수 없는 이유. 실측에서 효과만 없었으면 null일 수 있다
	 * @param before 적용 전 실측. 실행하지 못했으면 null
	 */
	public static LlmAttempt of(String content, String problem, Measurement before, Measurement after) {
		if (before == null || after == null) {
			return new LlmAttempt(content, "That answer cannot be used: " + problem + (SuggestionGuard.ONE_INDEX_ONLY.equals(problem) ? SYNTAX : "") + AGAIN);
		}
		String measured = String.format(Locale.ROOT,
				"Your fix was applied to a copy of the database and measured, and it is not usable: %s%nRows returned: %d -> %d. Rows read: %d -> %d. Time: %.1f ms -> %.1f ms.%nEXPLAIN after your fix:%n%s",
				problem == null ? "it does not make the query faster." : problem, before.getRowsReturned(), after.getRowsReturned(), before.getRowsExamined(), after.getRowsExamined(),
				before.getExecTimeMs(), after.getExecTimeMs(), LlmAdvisor.planTable(after.getPlan()));
		return new LlmAttempt(content, measured.replace("\r\n", "\n") + AGAIN);
	}

}
