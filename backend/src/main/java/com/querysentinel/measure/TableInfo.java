package com.querysentinel.measure;

import java.util.List;
import java.util.Map;

/** columns는 컬럼 이름(소문자) → 데이터 타입(소문자). estimatedRows는 통계 추정치다. */
public record TableInfo(String name, long estimatedRows, Map<String, String> columns, List<IndexInfo> indexes) {
}
