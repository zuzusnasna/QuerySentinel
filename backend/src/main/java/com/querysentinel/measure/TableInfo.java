package com.querysentinel.measure;

import java.util.List;
import java.util.Map;

/**
 * columns는 컬럼 이름(소문자) → 데이터 타입(소문자). estimatedRows는 통계 추정치다.
 * @param generated 생성 컬럼 이름(소문자) → information_schema에 적힌 식
 */
public record TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes, Map<String, String> generated) {

	public TableInfo {
		generated = generated == null ? Map.of() : generated;
	}

	public TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes) {
		this(name, estimatedRows, columns, indexes, Map.of());
	}

}
