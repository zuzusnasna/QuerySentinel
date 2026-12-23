package com.querysentinel.schema;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 감시 쿼리가 테이블과 인덱스를 어떻게 읽는지 측정한 실행 계획으로 알아낸다. */
record TableReaders(List<Reader> readers) {

	/**
	 * @param tables 쿼리에 나오는 테이블 이름. 소문자
	 * @param baseline 기준 측정. 없으면 null
	 * @param latest 기준과 현재 가운데 더 최근 측정. 없으면 null
	 */
	record Reader(String name, String sql, Set<String> tables, Measurement baseline, Measurement latest) {

		/** 인덱스 이름은 다른 테이블과 겹칠 수 있어, 그 측정이 본 인덱스인지도 확인한다. */
		private static boolean uses(Measurement measurement, IndexInfo index) {
			return measurement != null && measurement.getIndexes().contains(index)
					&& measurement.getPlan().stream().anyMatch(row -> index.name().equals(row.key()));
		}

		private boolean reads(String table) {
			return tables.contains(table.toLowerCase(Locale.ROOT));
		}

		private boolean scans(String table) {
			return latest != null && reads(table)
					&& latest.getPlan().stream().anyMatch(row -> row.isFullTableScan() && isTable(row, table));
		}

		/** 실행 계획에는 별칭이 나오므로 쿼리에서 그 별칭을 붙인 테이블인지 찾는다. */
		private boolean isTable(PlanRow row, String table) {
			return tables.size() == 1 || row.table().equalsIgnoreCase(table) || Pattern
				.compile("(?<![\\w$])`?" + Pattern.quote(table) + "`?\\s+(AS\\s+)?`?" + Pattern.quote(row.table()) + "`?(?![\\w$])",
						Pattern.CASE_INSENSITIVE)
				.matcher(sql)
				.find();
		}

	}

	List<String> of(String table) {
		return readers.stream().filter(reader -> reader.reads(table)).map(Reader::name).toList();
	}

	List<String> using(IndexInfo index) {
		return readers.stream().filter(reader -> Reader.uses(reader.latest(), index)).map(Reader::name).toList();
	}

	List<String> scanning(String table) {
		return readers.stream().filter(reader -> reader.scans(table)).map(Reader::name).toList();
	}

	/** 기준을 잴 때 쓰던 인덱스 가운데 지금 테이블에 없는 것 → 그 인덱스를 쓰던 쿼리 */
	Map<IndexInfo, List<String>> missing(TableInfo table) {
		Map<IndexInfo, List<String>> missing = new LinkedHashMap<>();
		readers.stream()
			.filter(reader -> reader.baseline() != null)
			.flatMap(reader -> reader.baseline().getIndexes().stream())
			.distinct()
			.filter(index -> index.table().equals(table.name())
					&& table.indexes().stream().noneMatch(each -> each.name().equals(index.name())))
			.forEach(index -> {
				List<String> names = readers.stream()
					.filter(reader -> Reader.uses(reader.baseline(), index))
					.map(Reader::name)
					.toList();
				if (!names.isEmpty()) {
					missing.put(index, names);
				}
			});
		return missing;
	}

}
