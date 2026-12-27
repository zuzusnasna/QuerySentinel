package com.querysentinel.sandbox;

import com.querysentinel.advisor.Suggestion;
import com.querysentinel.common.DdlSyntax;
import com.querysentinel.common.Engine;
import com.querysentinel.judge.Status;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanExplainer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 검증 결과를 사람이 판단할 수 있게 푼 설명. 저장된 측정값에서만 만든다. */
record VerificationReport(List<String> findings, List<String> cautions, String rollbackDdl) {

	private static final Pattern NEW_INDEX = DdlSyntax
		.compile("(?:CREATE\\s+(?:UNIQUE\\s+)?INDEX|ADD\\s+(?:UNIQUE\\s+)?(?:INDEX|KEY))\\s+(" + DdlSyntax.NAME + ")");

	private static final Pattern TABLE = DdlSyntax.compile("\\b(?:ON|TABLE)\\s+(" + DdlSyntax.NAME + ")");

	/** 쓰기 시간이 이만큼 늘면 알린다. */
	private static final double WRITE_SLOWDOWN = 1.2;

	static VerificationReport of(Suggestion suggestion, Verification verification, Measurement before,
			Measurement after) {
		return new VerificationReport(findings(suggestion, before, after), cautions(suggestion, verification, before, after),
				suggestion.getDdl() == null ? null : rollback(suggestion.getDdl()));
	}

	/** 되돌리는 문장을 그 DB의 문법으로 바꾼다. */
	VerificationReport in(Engine engine) {
		return new VerificationReport(findings, cautions, engine.showDdl(rollbackDdl));
	}

	private static List<String> findings(Suggestion suggestion, Measurement before, Measurement after) {
		List<String> findings = new ArrayList<>();
		boolean partial = before.isRowsPartial() || after.isRowsPartial();
		findings.add(partial ? "MySQL이 임시 결과를 만들며 읽은 행을 세지 않아 조회 행 수는 비교하지 않았습니다. 시간으로 판단하세요."
				: String.format(Locale.ROOT, "결과 %,d행을 얻으려고 읽는 행이 %,d행에서 %,d행으로 바뀌었습니다.", after.getRowsReturned(),
				before.getRowsExamined(), after.getRowsExamined()));
		if (suggestion.getPredictedRows() != null && !partial) {
			findings.add(compareWithPrediction(suggestion.getPredictedRows(), after.getRowsExamined()));
		}
		List<String> plan = PlanExplainer.explain(before.getPlan(), after.getPlan());
		findings.addAll(plan.isEmpty() ? List.of("테이블별 접근 방식은 그대로입니다. 차이는 쿼리 구조나 측정 오차에서 나왔습니다.") : plan);
		if (before.getMinTimeMs() != null && after.getMinTimeMs() != null) {
			boolean overlap = before.getMinTimeMs() <= after.getMaxTimeMs()
					&& after.getMinTimeMs() <= before.getMaxTimeMs();
			findings.add(String.format(Locale.ROOT, "적용 전 %d회는 %.2f~%.2fms, 적용 후 %d회는 %.2f~%.2fms였습니다. %s",
					before.getSampleCount(), before.getMinTimeMs(), before.getMaxTimeMs(), after.getSampleCount(), after.getMinTimeMs(),
					after.getMaxTimeMs(), overlap ? "두 범위가 겹쳐 시간 차이는 확실하지 않습니다." : "두 범위가 겹치지 않아 오차로 보기 어렵습니다."));
		}
		return findings;
	}

	private static String compareWithPrediction(long predicted, long actual) {
		String verdict = actual <= predicted * 1.2 + 10 ? "예상대로 줄었습니다."
				: "예상보다 많이 읽습니다. 인덱스가 일부 조건에만 쓰이고 있을 수 있습니다.";
		return String.format(Locale.ROOT, "예상은 약 %,d행, 실측은 %,d행입니다. %s", predicted, actual, verdict);
	}

	private static List<String> cautions(Suggestion suggestion, Verification verification, Measurement before,
			Measurement after) {
		List<String> cautions = new ArrayList<>();
		if (verification.getImpacts() != null) {
			List<String> worse = verification.getImpacts()
				.stream()
				.filter(impact -> impact.status() != Status.OK)
				.map(QueryImpact::name)
				.toList();
			if (!worse.isEmpty()) {
				cautions.add("다른 감시 쿼리가 느려졌습니다: " + String.join(", ", worse) + ". 적용하기 전에 확인하세요.");
			}
		}
		if (verification.getWriteBeforeMs() != null && verification.getWriteAfterMs() != null
				&& verification.getWriteAfterMs() >= verification.getWriteBeforeMs() * WRITE_SLOWDOWN) {
			cautions.add(String.format(Locale.ROOT, "이 테이블에 1,000행을 넣는 시간이 %.1f배가 됐습니다(%.1f → %.1fms). 쓰기가 많은 테이블이면 이득과 비교하세요.",
					verification.getWriteAfterMs() / verification.getWriteBeforeMs(), verification.getWriteBeforeMs(),
					verification.getWriteAfterMs()));
		}
		if (suggestion.getRewrittenSql() != null) {
			cautions.add("이 파라미터와 지금 데이터에서 같은 행이 나오는 것만 확인했습니다. 행 순서와 다른 값에서의 결과는 테스트로 확인하세요.");
		}
		if (suggestion.getDdl() != null) {
			cautions.add("운영 테이블이 크면 인덱스를 만드는 동안 디스크와 CPU를 씁니다. 사용량이 적은 시간에 적용하세요.");
		}
		cautions.add("샘플 데이터에서 측정한 값입니다. 운영 데이터의 크기와 분포가 다르면 개선 폭도 달라집니다.");
		return cautions;
	}

	/** 추가한 인덱스를 되돌리는 문장 */
	private static String rollback(String ddl) {
		List<String> statements = DdlSyntax.statements(ddl).stream().map(VerificationReport::rollbackOneTable).collect(Collectors.toList());
		return statements.contains(null) ? null : String.join(";\n", statements);
	}

	private static String rollbackOneTable(String ddl) {
		var table = TABLE.matcher(ddl);
		if (!table.find()) {
			return null;
		}
		String drops = NEW_INDEX.matcher(ddl)
			.results()
			.map(match -> "DROP INDEX " + match.group(1))
			.reduce((a, b) -> a + ", " + b)
			.orElseThrow();
		return "ALTER TABLE " + table.group(1) + " " + drops;
	}

}
