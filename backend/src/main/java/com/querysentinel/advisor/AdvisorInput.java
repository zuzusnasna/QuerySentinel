package com.querysentinel.advisor;

import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.TableInfo;
import java.util.Map;

/**
 * @param baseline 기준 측정. 없으면 null
 * @param matchingRows WHERE 조건에 맞는 행 수. 셀 수 없는 구조면 null
 */
record AdvisorInput(String sql, Map<String, TableInfo> schema, Measurement baseline, Measurement current,
		Long matchingRows) {
}
