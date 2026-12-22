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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 인덱스 추가 규칙: 기준 시점에 있다가 사라진 인덱스 복구, 조건에 맞는 새 복합 인덱스. */
final class IndexRule {

	private static final Set<String> NOT_INDEXABLE = Set.of("text", "tinytext", "mediumtext", "longtext", "blob",
			"tinyblob", "mediumblob", "longblob", "json", "geometry");

	private static final int MAX_COVERING_COLUMNS = 3;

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
			boolean restorable = !index.name().equals("PRIMARY")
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
		List<Draft> drafts = new ArrayList<>();
		for (TableUsage usage : usages) {
			PlanRow row = planRow(input.current().getPlan(), usage.alias).orElse(null);
			if (row == null || !needsIndex(row)) {
				continue;
			}
			boolean driving = isDriving(input.current().getPlan(), row);
			candidate(input.schema().get(usage.table), usage, driving).ifPresent(columns -> {
				String ddl = IndexDdl.create(input.schema().get(usage.table), columns);
				boolean sorted = usage.range.isEmpty() && !usage.sort.isEmpty();
				Long predicted = RowPrediction.rows(input, SelectParser.parse(input.sql()).select(), sorted);
				drafts.add(new Draft("ADD_INDEX", Type.INDEX, ddl, null, null,
						reason(usage, row, columns, driving) + " 인덱스가 늘면 이 테이블의 쓰기 비용과 디스크 사용량도 늘어납니다.",
						RowPrediction.describe(input, predicted), predicted));
			});
		}
		return drafts;
	}

	/** 등치(조인 포함) → 정렬 또는 범위 순으로 컬럼을 놓는다. 이미 같은 앞부분을 가진 인덱스가 있으면 비운다. */
	static Optional<List<String>> candidate(TableInfo table, TableUsage usage, boolean driving) {
		List<String> columns = new ArrayList<>(usage.equality);
		if (!driving) {
			usage.join.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		}
		int matched = columns.size();
		List<String> group = usage.group.stream().filter(column -> !columns.contains(column)).toList();
		List<SortColumn> sort = usage.sort.stream().filter(column -> !columns.contains(column.column())).toList();
		String range = usage.range.stream().filter(column -> !columns.contains(column)).findFirst().orElse(null);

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
	private static boolean isDriving(List<PlanRow> plan, PlanRow row) {
		return !row.selectType().contains("SUBQUERY") && plan.stream()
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
				: "조건에 꼭 맞는 인덱스가 없습니다(type=" + row.accessType() + ", key=" + row.key() + ", Extra=" + row.extra() + ").";
		return usage.table + " 테이블을 " + access + " " + String.join(" → ", parts) + " 순서로 복합 인덱스를 만들면 필요한 행만 읽습니다.";
	}

	private static String formatRows(Long rows) {
		return rows == null ? "?" : String.format(Locale.ROOT, "%,d", rows);
	}

}
