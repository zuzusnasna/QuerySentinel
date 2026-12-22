package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticIssue.Severity;
import java.util.List;

/**
 * 진단에서 찾은 문제 하나와 해결 방법.
 * @param tableRows 테이블의 예상 행 수. 테이블이 하나로 정해지지 않거나 모르면 null
 * @param ddl 그대로 실행할 수 있는 문장. 없으면 null
 * @param places 이 문제가 있는 쿼리. 스키마만의 문제면 비어 있다
 * @param placeCount 쿼리가 많아 places에 다 담지 못했을 때도 전체 수
 */
record Finding(Severity severity, String code, String title, String table, Long tableRows, String reason, String fix, String ddl,
		String rewrittenSql, List<Place> places, int placeCount) {

	record Place(String source, int line, String sql, FoundQuery.Stats stats) {
	}

}
