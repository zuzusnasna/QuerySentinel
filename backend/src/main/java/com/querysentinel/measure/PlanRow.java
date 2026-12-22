package com.querysentinel.measure;

/** EXPLAIN 표 형식의 한 줄. table은 쿼리에서 쓴 별칭이다. */
public record PlanRow(String selectType, String table, String accessType, String possibleKeys, String key, Long rows,
		Double filtered, String extra) {

	public boolean isFullTableScan() {
		return "ALL".equals(accessType) && !isDerived();
	}

	/** 파생 테이블이나 서브쿼리 결과. 이름이 {@code <derived2>}처럼 나온다. */
	public boolean isDerived() {
		return table == null || table.startsWith("<");
	}

	public boolean extraContains(String text) {
		return extra != null && extra.contains(text);
	}

}
