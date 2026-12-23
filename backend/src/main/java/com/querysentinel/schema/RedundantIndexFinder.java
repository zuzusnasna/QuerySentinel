package com.querysentinel.schema;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;

/** 같은 테이블의 다른 인덱스가 앞부분으로 이미 포함하는 인덱스를 찾는다. */
public final class RedundantIndexFinder {

	public record Redundant(IndexInfo index, IndexInfo coveredBy) {
	}

	private RedundantIndexFinder() {
	}

	public static List<Redundant> find(TableInfo table) {
		List<Redundant> found = new ArrayList<>();
		List<IndexInfo> kept = new ArrayList<>(table.indexes());
		for (IndexInfo index : table.indexes()) {
			kept.stream().filter(other -> other != index && covers(other, index)).findFirst().ifPresent(other -> {
				found.add(new Redundant(index, other));
				// 똑같은 인덱스 둘이 서로를 근거로 모두 지워지지 않게 한다
				kept.remove(index);
			});
		}
		return found;
	}

	private static boolean covers(IndexInfo other, IndexInfo index) {
		if (index.isPartial() || other.isPartial() || index.name().equals("PRIMARY") || !other.startsWith(index.columns())) {
			return false;
		}
		// 유니크 인덱스는 중복 값을 막는 역할이 있어, 똑같은 유니크 인덱스가 있을 때만 중복이다
		return !index.unique() || (other.unique() && other.columns().size() == index.columns().size());
	}

}
