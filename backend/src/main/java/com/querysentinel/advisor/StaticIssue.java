package com.querysentinel.advisor;

import java.util.List;

/**
 * 쿼리를 실행하지 않고 구문과 스키마만 보고 찾은 문제.
 * @param table 문제가 있는 테이블. 특정할 수 없으면 null
 * @param indexColumns 추가할 인덱스의 컬럼. 인덱스로 풀 문제가 아니면 비어 있다
 * @param rewrittenSql 바로 바꿔 쓸 수 있는 쿼리. 없으면 null
 */
public record StaticIssue(Severity severity, String code, String title, String table, String reason, String fix,
		List<String> indexColumns, String rewrittenSql) {

	/** 심한 것부터 */
	public enum Severity {

		HIGH, MEDIUM, LOW

	}

}
