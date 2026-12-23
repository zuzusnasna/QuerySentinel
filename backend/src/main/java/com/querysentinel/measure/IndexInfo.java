package com.querysentinel.measure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;

/** @param partial 일부 행만 담은 PostgreSQL의 부분 인덱스면 그 조건. 아니면 null이고, 예전에 저장한 측정에는 없다 */
public record IndexInfo(String table, String name, boolean unique, List<String> columns, String partial) {

	public IndexInfo(String table, String name, boolean unique, List<String> columns) {
		this(table, name, unique, columns, null);
	}

	/** 저장하는 JSON에 들어가지 않게 한다 */
	@JsonIgnore
	public boolean isPartial() {
		return partial != null;
	}

	/** 이 인덱스의 앞부분이 주어진 컬럼 순서와 같으면 참. */
	public boolean startsWith(List<String> prefix) {
		return columns.size() >= prefix.size() && columns.subList(0, prefix.size()).equals(prefix);
	}

}
