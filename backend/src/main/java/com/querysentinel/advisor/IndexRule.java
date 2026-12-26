package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.sf.jsqlparser.statement.select.Select;

/** 인덱스 추가 규칙: 기준 시점에 있다가 사라진 인덱스 복구, 조건에 맞는 새 복합 인덱스. */
final class IndexRule {

	private static final Set<String> NOT_INDEXABLE = Set.of("text", "tinytext", "mediumtext", "longtext", "blob",
			"tinyblob", "mediumblob", "longblob", "json", "geometry");

	private static final int MAX_COVERING_COLUMNS = 3;

	/** 인덱스로 찾은 행을 본문에서 하나씩 읽는 것은 차례로 읽는 것보다 비싸, 이보다 많이 읽으면 전체를 읽는 편이 빠르다(샘플 DB 실측). */
	private static final double MAX_LOOKUP_SHARE = 0.15;

	/** 한 행을 읽는 비용이 지금과 비슷하면, 읽는 행이 이만큼은 줄어야 한다. */
	private static final double MIN_REMAINING_SHARE = 0.8;

	/** 전체를 읽지 않으면서 이보다 적게 읽는 쿼리는 더 줄일 것이 없다. */
	private static final long FEW_ROWS = 100;

	private IndexRule() {
	}

	/** 기준 계획이 실제로 쓰던 인덱스가 지금 없으면 같은 정의로 다시 만든다. */
	static List<Draft> restoreMissing(AdvisorInput input) {
		if (input.baseline() == null) {
			return List.of();
		}
		List<Draft> drafts = new ArrayList<>();
		for (IndexInfo index : input.baseline().getIndexes()) {
			TableInfo table = input.schema().get(index.table());
			boolean used = input.baseline().getPlan().stream().anyMatch(row -> index.name().equals(row.key()));
			boolean restorable = !index.isPartial() && !index.name().equals("PRIMARY")
					&& index.columns().stream().noneMatch(column -> column.startsWith("("));
			if (table == null || !used || !restorable
					|| table.indexes().stream().anyMatch(existing -> existing.startsWith(index.columns()))) {
				continue;
			}
			drafts.add(new Draft("RESTORE_INDEX", Type.INDEX, IndexDdl.recreate(index), null, null,
					String.format("기준 측정 때 이 쿼리가 쓰던 인덱스 %s(%s)가 지금은 %s 테이블에 없습니다. 같은 정의로 다시 만듭니다.",
							index.name(), String.join(", ", index.columns()), index.table()),
					String.format(Locale.ROOT, "기준 측정값(%.2fms, %,d행 조회) 수준으로 돌아갈 것으로 예상합니다.",
							input.baseline().getExecTimeMs(), input.baseline().getRowsExamined()),
					input.baseline().getRowsExamined()));
		}
		return drafts;
	}

	static List<Draft> addMissing(AdvisorInput input, List<TableUsage> usages) {
		Map<String, TableInfo> schema = PartialIndexes.resolve(SelectParser.parse(input.sql()).select(), input.schema());
		List<Draft> drafts = new ArrayList<>();
		for (TableUsage usage : usages) {
			PlanRow row = planRow(input.current().getPlan(), usage.alias).orElse(null);
			if (row == null || !needsIndex(row) || alreadyReadsFew(input, row)) {
				continue;
			}
			TableInfo table = schema.get(usage.table);
			// 키로 한 행씩 찾는 테이블은, 조건의 인덱스로 이 테이블부터 읽게 할 때만 이득이다
			if ("eq_ref".equals(row.accessType()) && (usage.nullable || usage.isIndexed(table))) {
				continue;
			}
			Select select = SelectParser.parse(input.sql()).select();
			if (stopsEarlierBySort(input, select, usage, row)) {
				usage.range.clear();
			}
			boolean driving = "eq_ref".equals(row.accessType()) || isDriving(input.current().getPlan(), row, usage)
					&& !couldBeLookedUp(usage, usages);
			candidate(table, usage, driving).ifPresent(columns -> {
				String ddl = IndexDdl.create(table, columns);
				boolean sorted = usage.range.isEmpty() && !usage.sort.isEmpty();
				Long predicted = usage.extreme && sorted ? input.matchingRows() == null ? null : Long.valueOf(1)
						: RowPrediction.rows(input, select, sorted);
				List<String> chosen = columns;
				if (readsTooMuch(input, row, predicted, covers(table, usage, chosen))) {
					chosen = covering(table, usage, columns).orElse(null);
					if (chosen == null || readsTooMuch(input, row, predicted, true)) {
						return;
					}
					ddl = IndexDdl.create(table, chosen);
				}
				drafts.add(new Draft("ADD_INDEX", Type.INDEX, ddl, null, null,
						reason(usage, row, columns, driving) + " 인덱스가 늘면 이 테이블의 쓰기 비용과 디스크 사용량도 늘어납니다.",
						RowPrediction.describe(input, predicted), predicted));
			});
		}
		return drafts;
	}

	/** 조건에 맞는 행이 너무 많으면, 정렬 순서로 읽다가 LIMIT에서 멈추는 편이 빠르다. */
	private static boolean stopsEarlierBySort(AdvisorInput input, Select select, TableUsage usage, PlanRow row) {
		return !usage.range.isEmpty() && !usage.sort.isEmpty() && !usage.extreme && input.matchingRows() != null
				&& RowPrediction.rows(input, select, true) < input.matchingRows()
				&& readsTooMuch(input, row, input.matchingRows(), false);
	}

	/** 조건 없이 먼저 읽는 테이블도, 조인 컬럼에 인덱스가 있으면 조건이 있는 테이블부터 읽고 짝만 찾을 수 있다. */
	private static boolean couldBeLookedUp(TableUsage usage, List<TableUsage> usages) {
		return !usage.hasFilter() && usage.ors.isEmpty() && !usage.join.isEmpty()
				&& usages.stream().anyMatch(other -> other != usage && (other.hasFilter() || !other.ors.isEmpty()));
	}

	/** 인덱스를 만들어도 읽는 비용이 줄지 않는지. 예상 행 수를 모르면 판단하지 않는다. */
	static boolean readsTooMuch(AdvisorInput input, PlanRow row, Long predicted, boolean covering) {
		double share = covering || !readsWholeTable(row) ? MIN_REMAINING_SHARE : MAX_LOOKUP_SHARE;
		return predicted != null && !input.current().isRowsPartial() && predicted > share * input.current().getRowsExamined();
	}

	static boolean alreadyReadsFew(AdvisorInput input, PlanRow row) {
		return !row.isFullTableScan() && !input.current().isRowsPartial() && input.current().getRowsExamined() < FEW_ROWS;
	}

	static boolean readsWholeTable(PlanRow row) {
		return row.isFullTableScan() || "index".equals(row.accessType());
	}

	private static final int MAX_WIDE_COVERING_COLUMNS = 4;

	/** 행을 하나씩 찾기에는 너무 많아도, 쓰는 컬럼이 몇 개뿐이면 인덱스만 읽어 답할 수 있다. */
	private static Optional<List<String>> covering(TableInfo table, TableUsage usage, List<String> columns) {
		if (usage.referenced == null || usage.referenced.size() > MAX_WIDE_COVERING_COLUMNS) {
			return Optional.empty();
		}
		List<String> wide = new ArrayList<>(columns);
		usage.referenced.stream().filter(column -> !wide.contains(column) && !wide.contains(column + " DESC")).forEach(wide::add);
		boolean useful = wide.size() > columns.size() && wide.size() <= MAX_WIDE_COVERING_COLUMNS && covers(table, usage, wide)
				&& wide.stream().noneMatch(column -> NOT_INDEXABLE.contains(table.columns().get(column.replace(" DESC", ""))));
		return useful ? Optional.of(wide) : Optional.empty();
	}

	/** 본문을 읽지 않고 인덱스만으로 답할 수 있는지. 보조 인덱스 끝에는 기본 키가 붙어 있다. */
	private static boolean covers(TableInfo table, TableUsage usage, List<String> columns) {
		List<String> stored = new ArrayList<>(columns.stream().map(column -> column.replace(" DESC", "")).toList());
		table.indexes().stream().filter(index -> table.clustered() && index.name().equals("PRIMARY")).forEach(index -> stored.addAll(index.columns()));
		return usage.referenced != null && stored.containsAll(usage.referenced);
	}

	/** 등치(조인 포함) → 정렬 또는 범위 순으로 컬럼을 놓는다. 이미 같은 앞부분을 가진 인덱스가 있으면 비운다. */
	static Optional<List<String>> candidate(TableInfo table, TableUsage usage, boolean driving) {
		List<String> columns = new ArrayList<>(usage.equality);
		usage.truthy.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		if (!driving) {
			usage.join.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		}
		// IN 목록은 값마다 범위를 찾으므로, 그 뒤에 범위 컬럼을 하나 더 쓸 수 있다
		if (usage.listed.size() > 1 || usage.range.stream().anyMatch(column -> !usage.listed.contains(column))) {
			usage.listed.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		}
		int matched = columns.size();
		// 유니크 컬럼으로 묶으면 한 행이 한 묶음이라 인덱스로 모을 것이 없다
		boolean eachRow = table.indexes().stream().anyMatch(index -> index.unique() && usage.group.containsAll(index.columns()));
		List<String> group = eachRow ? List.of() : usage.group.stream().filter(column -> !columns.contains(column)).toList();
		List<SortColumn> sort = usage.sort.stream().filter(column -> !columns.contains(column.column())).toList();
		String range = usage.range.stream().filter(column -> !columns.contains(column)).findFirst().orElse(null);
		// 다른 조건이 없으면, 계산한 값이나 서브쿼리의 결과로 찾는 컬럼이 유일한 길이다
		if (columns.isEmpty() && range == null) {
			usage.derivedJoin.stream().findFirst().ifPresent(columns::add);
		}

		if (range != null) {
			columns.add(range);
		}
		else if (!group.isEmpty()) {
			columns.addAll(group);
			boolean canCover = usage.referenced != null && usage.referenced.size() <= MAX_COVERING_COLUMNS;
			if (canCover) {
				usage.referenced.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
			}
		}
		else {
			boolean mixed = sort.stream().map(SortColumn::descending).distinct().count() > 1;
			sort.forEach(column -> columns.add(column.column() + (mixed && column.descending() ? " DESC" : "")));
		}

		boolean indexable = columns.stream()
			.map(column -> table.columns().get(column.replace(" DESC", "")))
			.noneMatch(type -> type == null || NOT_INDEXABLE.contains(type));
		boolean exists = table.indexes().stream().anyMatch(index -> serves(index, columns, matched));
		return columns.isEmpty() || !indexable || exists ? Optional.empty() : Optional.of(columns);
	}

	/** 등치 조건끼리는 순서가 달라도 같은 범위를 찾으므로, 앞의 matched개는 순서를 보지 않는다. */
	private static boolean serves(IndexInfo index, List<String> columns, int matched) {
		return index.columns().size() >= columns.size()
				&& Set.copyOf(index.columns().subList(0, matched)).equals(Set.copyOf(columns.subList(0, matched)))
				&& index.columns().subList(matched, columns.size()).equals(columns.subList(matched, columns.size()));
	}

	static boolean needsIndex(PlanRow row) {
		return row.isFullTableScan() || "index".equals(row.accessType()) || row.extraContains("Using filesort")
				|| row.extraContains("Using temporary")
				|| (row.extraContains("Using where") && row.filtered() != null && row.filtered() < 50);
	}

	static Optional<PlanRow> planRow(List<PlanRow> plan, String alias) {
		return plan.stream().filter(row -> alias.equalsIgnoreCase(row.table())).findFirst();
	}

	/** 같은 SELECT 안에서 먼저 읽는 테이블. 조인 컬럼 인덱스가 도움이 되지 않는다. */
	private static boolean isDriving(List<PlanRow> plan, PlanRow row, TableUsage usage) {
		// 결과를 모아 두는 서브쿼리는 좁힐 범위가 없으면 바깥 행마다 찾는 편이 낫다
		boolean lookedUp = row.selectType().contains("SUBQUERY") || row.selectType().equals("MATERIALIZED") && usage.range.isEmpty();
		return !lookedUp && plan.stream()
			.filter(each -> Objects.equals(each.selectType(), row.selectType()) && !each.isDerived())
			.findFirst()
			.filter(first -> first == row)
			.isPresent();
	}

	private static String reason(TableUsage usage, PlanRow row, List<String> columns, boolean driving) {
		List<String> parts = new ArrayList<>();
		if (!usage.equality.isEmpty()) {
			parts.add("등치 조건 " + String.join(", ", usage.equality));
		}
		if (!driving && !usage.join.isEmpty()) {
			parts.add("조인 조건 " + String.join(", ", usage.join));
		}
		usage.range.stream().filter(columns::contains).findFirst().ifPresent(column -> parts.add("범위 조건 " + column));
		if (usage.group.stream().anyMatch(columns::contains)) {
			parts.add("그룹 " + String.join(", ", usage.group));
		}
		if (usage.sort.stream().anyMatch(sort -> columns.stream().anyMatch(c -> c.startsWith(sort.column())))) {
			parts.add("정렬 " + String.join(", ", usage.sort.stream().map(SortColumn::column).toList()));
		}
		String access = row.isFullTableScan() ? "인덱스 없이 전체를 읽습니다(type=ALL, 예상 " + formatRows(row.rows()) + "행)."
				: "조건에 맞는 인덱스가 없습니다(type=" + row.accessType() + ", key=" + row.key() + ", Extra=" + row.extra() + ").";
		return usage.table + " 테이블을 " + access + " " + String.join(" → ", parts) + " 순서로 복합 인덱스를 만들면 필요한 행만 읽습니다.";
	}

	private static String formatRows(Long rows) {
		return rows == null ? "?" : String.format(Locale.ROOT, "%,d", rows);
	}

}
