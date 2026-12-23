package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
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

	/** OR로 묶인 조건마다, 갈래별로 이 테이블에 걸린 조건. 모든 갈래에 조건이 있는 것만 담는다. */
	final List<List<TableUsage>> ors = new ArrayList<>();

	/** 외부 조인에서 짝이 없으면 NULL로 채워지는 쪽 */
	boolean nullable;

	/** 바깥 쿼리의 행마다 찾는 서브쿼리 안의 테이블 */
	boolean correlated;

	/** 정렬이 ORDER BY가 아니라 MIN, MAX 하나를 찾으려는 것인지. 인덱스 끝의 한 행만 읽으면 된다. */
	boolean extreme;

	/** SELECT, WHERE, GROUP BY, ORDER BY에 나온 모든 컬럼. {@code *}가 있으면 null이다. */
	Set<String> referenced = new LinkedHashSet<>();

	TableUsage(String alias, String table) {
		this.alias = alias;
		this.table = table;
	}

	boolean hasFilter() {
		return !equality.isEmpty() || !range.isEmpty();
	}

	/** 조건의 첫 컬럼. 조건이 있을 때만 부른다. */
	String leading() {
		return equality.isEmpty() ? range.iterator().next() : equality.iterator().next();
	}

	/** 이 테이블의 조건 컬럼으로 시작하는 인덱스가 있는지 */
	boolean isIndexed(TableInfo info) {
		return info.indexes().stream().map(index -> index.columns().getFirst()).anyMatch(first -> equality.contains(first) || range.contains(first));
	}

}
