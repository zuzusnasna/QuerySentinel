package com.querysentinel.measure;

import java.util.List;

public record IndexInfo(String table, String name, boolean unique, List<String> columns) {

	/** 이 인덱스의 앞부분이 주어진 컬럼 순서와 같으면 참. */
	public boolean startsWith(List<String> prefix) {
		return columns.size() >= prefix.size() && columns.subList(0, prefix.size()).equals(prefix);
	}

}
