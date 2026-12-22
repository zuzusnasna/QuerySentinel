package com.querysentinel.advisor;

import java.util.Locale;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/** 필요한 행만 읽게 됐을 때의 조회 행 수를 예상한다. 테이블 하나를 읽는 쿼리만 예상할 수 있다. */
final class RowPrediction {

	private RowPrediction() {
	}

	private static final Pattern SELECT = Pattern.compile("\\bSELECT\\b", Pattern.CASE_INSENSITIVE);

	/** 조건에 맞는 행을 세는 쿼리. 예상할 수 없는 구조면 null */
	static String countSql(Select select) {
		boolean nested = SELECT.matcher(select.toString()).results().count() > 1;
		return !nested && select instanceof PlainSelect plain && plain.getFromItem() instanceof Table && plain.getJoins() == null
				&& plain.getWhere() != null ? "SELECT COUNT(*) FROM " + plain.getFromItem() + " WHERE " + plain.getWhere()
						: null;
	}

	/**
	 * @param sorted 새 인덱스가 정렬 순서까지 맞춰 주는지. 그러면 LIMIT만큼만 읽고 멈춘다
	 * @return 예상할 수 없으면 null
	 */
	static Long rows(AdvisorInput input, Select select, boolean sorted) {
		if (input.matchingRows() == null) {
			return null;
		}
		boolean stopsEarly = select instanceof PlainSelect plain && plain.getGroupBy() == null
				&& plain.getDistinct() == null && (plain.getOrderByElements() == null || sorted)
				&& input.current().getRowsReturned() > 0 && plain.getLimit() != null
				&& plain.getLimit().getRowCount() instanceof LongValue && plain.getOffset() == null
				&& plain.getLimit().getOffset() == null;
		return stopsEarly ? Math.min(input.matchingRows(), input.current().getRowsReturned()) : input.matchingRows();
	}

	static String describe(AdvisorInput input, Long predicted) {
		var current = input.current();
		String now = current.isRowsPartial()
				? String.format(Locale.ROOT, "지금은 %,d행을 돌려줍니다(읽은 행은 MySQL이 일부만 세어 적지 않습니다).", current.getRowsReturned())
				: String.format(Locale.ROOT, "지금은 %,d행을 읽어 %,d행을 돌려줍니다.", current.getRowsExamined(),
						current.getRowsReturned());
		if (predicted == null) {
			return now + " 구조가 복잡해 줄어들 폭은 미리 계산하지 않았습니다. 샌드박스 검증으로 확인하세요.";
		}
		if (predicted >= current.getRowsExamined()) {
			return now + " 읽는 행은 크게 줄지 않을 것으로 예상합니다. 효과는 정렬이나 한 행당 비용에서 나옵니다.";
		}
		double ratio = predicted / (double) current.getRowsExamined();
		String share = ratio < 0.001 ? "0.1% 미만" : String.format(Locale.ROOT, "%.1f%%", ratio * 100);
		return String.format(Locale.ROOT, "%s 필요한 행만 읽으면 약 %,d행(지금의 %s)으로 줄 것으로 예상합니다. 조건에 맞는 행을 실제로 세어 계산한 값입니다.", now,
				predicted, share);
	}

}
