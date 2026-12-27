package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;

/** 쿼리에서 테이블 하나(별칭 기준)의 컬럼이 어떻게 쓰이는지. 컬럼 이름은 소문자다. */
class TableUsage {

	/** @param nulls PostgreSQL에서 기본과 다른 NULL 순서({@code " NULLS LAST"}). 그 밖에는 빈 문자열 */
	record SortColumn(String column, boolean descending, String nulls) {
	}

	final String alias;

	final String table;

	final Set<String> equality = new LinkedHashSet<>();

	final Set<String> join = new LinkedHashSet<>();

	final Set<String> range = new LinkedHashSet<>();

	/** 앞 컬럼이 NULL일 때 대신 거르는 컬럼. 없으면 null */
	String fallback;

	/** equality 중 IS NULL로 거르는 것 */
	final Set<String> nulls = new LinkedHashSet<>();

	final Set<String> group = new LinkedHashSet<>();

	/** range 중 앞부분 LIKE로 찾는 것 */
	final Set<String> liked = new LinkedHashSet<>();

	/** 고른 행이 많은 조건({@code IS NOT NULL}, {@code NOT IN}). 다른 조건이 없을 때만 쓴다 */
	final Set<String> weak = new LinkedHashSet<>();

	/** 다른 테이블 컬럼 사이의 범위로 찾는 컬럼. 조인 컬럼 뒤에 놓는다 */
	final Set<String> joinRange = new LinkedHashSet<>();

	/** 집계하거나 묶는 SELECT의 테이블. 인덱스만 읽고 답하면 빨라진다 */
	boolean aggregated;

	/** 함수나 연산으로 감싸 인덱스로 찾을 수 없는 컬럼 → 그 표현식들 */
	final Map<String, Set<String>> wrapped = new LinkedHashMap<>();

	/** 스키마에 없는 이름(CTE, 파생 테이블)의 컬럼이나, 따로 한 번 실행하는 서브쿼리의 결과와 같은지 비교하는 컬럼. 규칙은 쓰지 않는다. */
	final Set<String> derivedJoin = new LinkedHashSet<>();

	/** {@code WHERE flagged}처럼 비교 없이 조건으로 쓴 컬럼. 0이 아닌 값의 범위를 찾는다. 규칙은 쓰지 않는다. */
	final Set<String> truthy = new LinkedHashSet<>();

	/** COALESCE나 IFNULL로 NULL 대신 넣은 값이 조건을 만족하는지. 상수끼리 비교할 수 있을 때만 있다. */
	final Map<String, Boolean> nullMatches = new LinkedHashMap<>();

	/** @param converted 숫자 컬럼을 문자열로 바꿔 쓴 비교 상대. 서브쿼리면 서브쿼리 전체다 */
	record NumberSide(String column, String converted) {
	}

	/** range 중 IN 목록이나 같은 컬럼끼리의 OR로 정확한 값을 찾는 것 */
	final Set<String> listed = new LinkedHashSet<>();

	/** 숫자와 비교해 인덱스를 못 쓰는 문자열 컬럼 → 비교하는 상대 */
	final Map<String, NumberSide> numberCompared = new LinkedHashMap<>();

	/** 서로 다른 테이블의 조건을 OR로 묶은 식에 이 테이블이 있는지 */
	boolean orAcrossTables;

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
		return info.indexes().stream().map(index -> index.names().getFirst()).anyMatch(first -> equality.contains(first) || range.contains(first));
	}

}
