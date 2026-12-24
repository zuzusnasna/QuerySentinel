package com.querysentinel.measure;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * columns는 컬럼 이름(소문자) → 데이터 타입(소문자). estimatedRows는 통계 추정치다.
 * @param generated 생성 컬럼 이름(소문자) → information_schema에 적힌 식
 * @param ignoringCase 비교할 때 대소문자를 가리지 않는 글자 컬럼(소문자)
 * @param clustered InnoDB처럼 행을 기본 키 순서로 저장하고 보조 인덱스 끝에 기본 키를 붙이는지. 없으면 그렇다고 본다
 */
public record TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes,
		Map<String, String> generated, Boolean clustered, Set<String> ignoringCase) {

	public TableInfo {
		generated = generated == null ? Map.of() : generated;
		clustered = clustered == null || clustered;
		ignoringCase = ignoringCase == null ? Set.of() : ignoringCase;
	}

	public TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes, Map<String, String> generated, Boolean clustered) {
		this(name, estimatedRows, columns, indexes, generated, clustered, Set.of());
	}

	public TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes) {
		this(name, estimatedRows, columns, indexes, Map.of(), true);
	}

}
