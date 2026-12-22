package com.querysentinel.advisor;

import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.TableInfo;
import java.util.Map;

/** @param baseline 기준 측정. 없으면 null */
record AdvisorInput(String sql, Map<String, TableInfo> schema, Measurement baseline, Measurement current) {
}
