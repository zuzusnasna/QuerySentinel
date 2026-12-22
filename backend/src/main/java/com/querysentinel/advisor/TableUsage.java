package com.querysentinel.advisor;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;

/** 쿼리에서 테이블 하나(별칭 기준)의 컬럼이 어떻게 쓰이는지. 컬럼 이름은 소문자다. */
class TableUsage {

	record SortColumn(String column, boolean descending) {
	}

	final String alias;

	final String table;

	final Set<String> equality = new LinkedHashSet<>();

	final Set<String> join = new LinkedHashSet<>();

	final Set<String> range = new LinkedHashSet<>();

	final Set<String> group = new LinkedHashSet<>();

	/** ORDER BY 전체가 이 테이블 컬럼일 때만 채운다. */
	final List<SortColumn> sort = new ArrayList<>();

	/** SELECT, WHERE, GROUP BY, ORDER BY에 나온 모든 컬럼. {@code *}가 있으면 null이다. */
	Set<String> referenced = new LinkedHashSet<>();

	TableUsage(String alias, String table) {
		this.alias = alias;
		this.table = table;
	}

}
