package com.querysentinel.measure;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 두 실행 계획의 차이를 문장으로 설명한다. */
public final class PlanExplainer {

	private static final Map<String, String> ACCESS = Map.of("ALL", "테이블 전체 읽기", "index", "인덱스 전체 읽기", "range",
			"인덱스의 필요한 범위만 읽기", "ref", "인덱스에서 값이 같은 행만 찾기", "eq_ref", "키로 한 행씩 찾기", "const", "키로 한 행만 찾기",
			"index_merge", "여러 인덱스를 합쳐 찾기");

	private static final Map<String, String> EXTRA = Map.of("Using filesort", "정렬 작업이", "Using temporary", "임시 테이블이",
			"Using index", "인덱스만 읽고 끝내는 방식(커버링)이");

	private PlanExplainer() {
	}

	public static List<String> explain(List<PlanRow> before, List<PlanRow> after) {
		List<String> changes = new ArrayList<>();
		for (PlanRow now : after) {
			before.stream()
				.filter(was -> Objects.equals(was.table(), now.table()))
				.findFirst()
				.ifPresent(was -> compare(was, now, changes));
		}
		return changes;
	}

	private static void compare(PlanRow was, PlanRow now, List<String> changes) {
		if (!Objects.equals(was.accessType(), now.accessType()) || !Objects.equals(was.key(), now.key())) {
			changes.add(String.format(Locale.ROOT, "%s: %s → %s. 옵티마이저가 읽을 것으로 본 행은 %s행에서 %s행이 됐습니다.", now.table(),
					access(was), access(now), rows(was), rows(now)));
		}
		for (String extra : List.of("Using filesort", "Using temporary", "Using index")) {
			boolean had = has(was, extra);
			if (had != has(now, extra)) {
				changes.add(now.table() + ": " + EXTRA.get(extra) + (had ? " 없어졌습니다." : " 생겼습니다."));
			}
		}
	}

	/** Extra는 {@code ;}로 나뉜 목록이다. Using index condition은 Using index와 다르다. */
	private static boolean has(PlanRow row, String extra) {
		return row.extra() != null && List.of(row.extra().split(";\\s*")).contains(extra);
	}

	private static String access(PlanRow row) {
		String type = row.accessType() == null ? "없음" : row.accessType();
		return ACCESS.getOrDefault(type, type) + "(" + type + (row.key() == null ? "" : ", " + row.key()) + ")";
	}

	private static String rows(PlanRow row) {
		return row.rows() == null ? "?" : String.format(Locale.ROOT, "%,d", row.rows());
	}

}
