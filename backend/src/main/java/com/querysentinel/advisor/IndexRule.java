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
import java.util.stream.Stream;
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
			PlanRow row = rowOf(input.current().getPlan(), usage, usages).orElse(null);
			if (row == null || alreadyReadsFew(input, row)) {
				continue;
			}
			TableInfo table = schema.get(usage.table);
			Optional<List<String>> wider = widened(table, usage, row);
			if (wider.isPresent()) {
				// 읽는 행은 같고 본문을 읽지 않게 되는 것이라 행 수로 거르지 않는다. 빨라지는지는 실측이 정한다
				drafts.add(new Draft("ADD_INDEX", Type.INDEX, IndexDdl.create(table, wider.get()), null, null,
						usage.table + " 테이블은 지금 인덱스로 찾은 행마다 본문을 읽습니다. 쿼리가 쓰는 컬럼을 모두 담으면 인덱스만 읽고 답합니다. 인덱스가 늘면 쓰기 비용과 디스크 사용량도 늘어납니다.",
						RowPrediction.describe(input, null), null));
				continue;
			}
			if (!needsIndex(row) && !readsFarMoreThanMatches(input, row)) {
				continue;
			}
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
			addIndex(input, select, usage, table, row, driving, drafts);
			// IN (서브쿼리)로 찾는 컬럼은 범위 컬럼 앞에 두면 값마다 범위를 찾는다
			if (usage.equality.isEmpty() && !usage.range.isEmpty() && !usage.derivedJoin.isEmpty()) {
				String found = usage.derivedJoin.iterator().next();
				if (!usage.range.contains(found)) {
					usage.equality.add(found);
					addIndex(input, select, usage, table, row, driving, drafts);
					usage.equality.remove(found);
				}
			}
			sortFirst(table, usage, driving).ifPresent(columns -> addDraft(input, select, usage, table, row, driving, columns, drafts));
			// IN 서브쿼리처럼 먼저 읽혀도 조인 컬럼으로 찾게 바꿀 수 있어, 조인 컬럼부터인 것도 낸다
			if (driving && !usage.join.isEmpty() && !usage.range.isEmpty()) {
				addIndex(input, select, usage, table, row, false, drafts);
			}
			// 범위로 먼저 읽는 테이블은 조인 컬럼까지 담으면 본문을 읽지 않는다. 순서는 범위 컬럼이 앞이어야 한다
			if (driving && !usage.join.isEmpty() && !usage.range.isEmpty() && usage.equality.isEmpty() && table.clustered()) {
				coveringDraft(input, select, usage, table, row, driving, List.of(usage.range.iterator().next()), drafts);
			}
			// 바깥 행마다 정렬해 읽는 서브쿼리는 고른 컬럼까지 담아야 DB가 그 인덱스를 고른다
			if (usage.correlated && !usage.sort.isEmpty() && usage.range.isEmpty() && table.clustered()) {
				// 같은 순서의 인덱스가 이미 있어도(candidate가 비어도) 커버링은 새 인덱스다
				List<String> ordered = new ArrayList<>(usage.equality);
				Stream.concat(usage.join.stream(), usage.sort.stream().map(SortColumn::column)).filter(column -> !ordered.contains(column)).forEach(ordered::add);
				coveringDraft(input, select, usage, table, row, driving, ordered, drafts);
			}
			// 조건 없는 연결 테이블은 어느 쪽에서 들어올지 몰라 두 순서를 모두 낸다
			if (!driving && !usage.hasFilter() && usage.join.size() == 2) {
				String first = usage.join.iterator().next();
				usage.join.remove(first);
				usage.join.add(first);
				addIndex(input, select, usage, table, row, false, drafts);
			}
			// 범위 조건이 여럿이면 어느 것이 더 거르는지 모르므로 다음 것도 내고 실측으로 고른다
			if (usage.equality.isEmpty() && usage.range.size() > 1) {
				String first = usage.range.iterator().next();
				usage.range.remove(first);
				usage.range.add(first);
				addIndex(input, select, usage, table, row, driving, drafts);
			}
		}
		correlatedCovering(input, schema, usages).ifPresent(drafts::add);
		return drafts;
	}

	private static void coveringDraft(AdvisorInput input, Select select, TableUsage usage, TableInfo table, PlanRow row, boolean driving,
			List<String> columns, List<Draft> drafts) {
		// 기본 키는 보조 인덱스 끝에 이미 붙어 있어 덧붙일 필요가 없다
		covering(table, usage, columns).map(wide -> wide.stream().filter(column -> columns.contains(column) || !primaryKey(table, column)).toList())
			.filter(wide -> wide.size() > columns.size())
			.ifPresent(wide -> addDraft(input, select, usage, table, row, driving, wide, drafts));
	}

	/** 같은 테이블을 같은 컬럼으로 찾는 서브쿼리가 여럿이면, 모두를 인덱스만 읽고 답하는 인덱스 하나를 낸다. */
	private static Optional<Draft> correlatedCovering(AdvisorInput input, Map<String, TableInfo> schema, List<TableUsage> usages) {
		List<TableUsage> subqueries = usages.stream().filter(usage -> usage.correlated && usage.referenced != null && usage.join.size() == 1
				&& usage.range.isEmpty() && usage.sort.isEmpty()).toList();
		if (subqueries.size() < 2 || subqueries.stream().map(usage -> usage.table + usage.join).distinct().count() != 1) {
			return Optional.empty();
		}
		TableInfo table = schema.get(subqueries.getFirst().table);
		List<String> columns = new ArrayList<>(subqueries.getFirst().join);
		subqueries.forEach(usage -> usage.equality.stream().filter(column -> !columns.contains(column)).forEach(columns::add));
		subqueries.forEach(usage -> usage.referenced.stream().filter(column -> !columns.contains(column) && !primaryKey(table, column)).forEach(columns::add));
		if (!table.clustered() || columns.size() < 2 || columns.size() > MAX_WIDE_COVERING_COLUMNS
				|| columns.stream().anyMatch(column -> NOT_INDEXABLE.contains(table.columns().get(column)))
				|| table.indexes().stream().anyMatch(index -> stored(table, index).containsAll(columns) && index.names().getFirst().equals(columns.getFirst()))) {
			return Optional.empty();
		}
		return Optional.of(new Draft("ADD_INDEX", Type.INDEX, IndexDdl.create(table, columns), null, null,
				subqueries.getFirst().table + " 테이블을 서브쿼리 " + subqueries.size() + "개가 같은 컬럼으로 찾습니다. 쓰는 컬럼을 모두 담은 인덱스 하나면 모두 인덱스만 읽고 답합니다. 인덱스가 늘면 쓰기 비용과 디스크 사용량도 늘어납니다.",
				RowPrediction.describe(input, null), null));
	}

	private static boolean primaryKey(TableInfo table, String column) {
		return table.indexes().stream().anyMatch(index -> index.name().equals("PRIMARY") && index.names().contains(column));
	}

	private static void addIndex(AdvisorInput input, Select select, TableUsage usage, TableInfo table, PlanRow row, boolean driving,
			List<Draft> drafts) {
		candidate(table, usage, driving).ifPresent(columns -> addDraft(input, select, usage, table, row, driving, columns, drafts));
	}

	private static void addDraft(AdvisorInput input, Select select, TableUsage usage, TableInfo table, PlanRow row, boolean driving,
			List<String> columns, List<Draft> drafts) {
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
				if (!table.clustered()) {
					ddl = IndexDdl.forPostgresLike(ddl, input.sql(), table);
				}
				drafts.add(new Draft("ADD_INDEX", Type.INDEX, ddl, null, null,
						reason(usage, row, columns, driving) + " 인덱스가 늘면 이 테이블의 쓰기 비용과 디스크 사용량도 늘어납니다.",
						RowPrediction.describe(input, predicted), predicted));
	}

	/** PostgreSQL은 IS NULL 컬럼 뒤의 순서를 정렬에 쓰지 못하므로, IS NULL 컬럼을 정렬 컬럼 뒤로 보낸다. 해당이 없으면 비어 있다. */
	static Optional<List<String>> sortFirst(TableInfo table, TableUsage usage, boolean driving) {
		List<String> nulls = usage.nulls.stream().filter(usage.equality::contains).toList();
		if (table.clustered() || usage.sort.isEmpty() || !usage.range.isEmpty() || nulls.isEmpty()) {
			return Optional.empty();
		}
		List<String> equality = List.copyOf(usage.equality);
		usage.equality.removeAll(nulls);
		Optional<List<String>> found = candidate(table, usage, driving)
			.map(columns -> Stream.concat(columns.stream(), nulls.stream().filter(column -> !columns.contains(column))).toList());
		usage.equality.clear();
		usage.equality.addAll(equality);
		return found;
	}

	/** 범위를 인덱스로 찾아 집계하지만 다른 컬럼을 읽으러 본문에 가는 경우, 그 컬럼까지 담은 인덱스 */
	private static Optional<List<String>> widened(TableInfo table, TableUsage usage, PlanRow row) {
		if (!usage.aggregated || usage.referenced == null || usage.referenced.size() > MAX_WIDE_COVERING_COLUMNS
				|| !("ref".equals(row.accessType()) || "range".equals(row.accessType()))
				|| usage.equality.isEmpty() && usage.range.isEmpty() && !usage.correlated) {
			return Optional.empty();
		}
		List<String> columns = new ArrayList<>(usage.equality);
		// 바깥 행마다 찾는 서브쿼리는 조인 컬럼이 등치 조건이다
		if (usage.correlated) {
			usage.join.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		}
		usage.range.stream().findFirst().ifPresent(columns::add);
		usage.referenced.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		boolean useful = columns.size() > 1 && columns.size() <= MAX_WIDE_COVERING_COLUMNS
				&& columns.stream().noneMatch(column -> NOT_INDEXABLE.contains(table.columns().get(column)))
				&& table.indexes().stream().noneMatch(index -> covers(table, usage, index.columns())
						&& (usage.equality.contains(index.columns().getFirst()) || usage.range.contains(index.columns().getFirst())
								|| usage.correlated && usage.join.contains(index.columns().getFirst())));
		return useful ? Optional.of(columns) : Optional.empty();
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
		usage.referenced.stream().filter(column -> wide.stream().noneMatch(each -> name(each).equals(column))).forEach(wide::add);
		boolean useful = wide.size() > columns.size() && wide.size() <= MAX_WIDE_COVERING_COLUMNS && covers(table, usage, wide)
				&& wide.stream().noneMatch(column -> NOT_INDEXABLE.contains(table.columns().get(name(column))));
		return useful ? Optional.of(wide) : Optional.empty();
	}

	/** 정렬 방향 같은 뒤에 붙인 말을 뗀 컬럼 이름 */
	private static String name(String column) {
		int space = column.indexOf(' ');
		return space < 0 ? column : column.substring(0, space);
	}

	/** 본문을 읽지 않고 인덱스만으로 답할 수 있는지. 보조 인덱스 끝에는 기본 키가 붙어 있다. */
	private static boolean covers(TableInfo table, TableUsage usage, List<String> columns) {
		List<String> stored = new ArrayList<>(columns.stream().map(IndexRule::name).toList());
		table.indexes().stream().filter(index -> table.clustered() && index.name().equals("PRIMARY")).forEach(index -> stored.addAll(index.columns()));
		return usage.referenced != null && stored.containsAll(usage.referenced);
	}

	/** 등치(조인 포함) → 정렬 또는 범위 순으로 컬럼을 놓는다. 이미 같은 앞부분을 가진 인덱스가 있으면 비운다. */
	static Optional<List<String>> candidate(TableInfo table, TableUsage usage, boolean driving) {
		List<String> columns = new ArrayList<>(usage.equality);
		usage.truthy.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
		if (!driving) {
			usage.join.stream().filter(column -> !columns.contains(column)).forEach(columns::add);
			if (!usage.join.isEmpty() && usage.range.isEmpty()) {
				usage.joinRange.stream().filter(column -> !columns.contains(column)).findFirst().ifPresent(columns::add);
			}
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
			// 정렬에 이미 있는 컬럼을 또 넣으면 컬럼이 겹쳐 인덱스를 만들 수 없다
			Stream.concat(usage.derivedJoin.stream(), usage.weak.stream())
				.filter(column -> sort.stream().noneMatch(sorted -> sorted.column().equals(column)))
				.findFirst()
				.ifPresent(columns::add);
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
			// NULL 순서를 적으면 방향도 함께 적어야 그 순서가 된다
			boolean ordered = sort.stream().anyMatch(column -> !column.nulls().isEmpty());
			sort.forEach(column -> columns.add(column.column() + ((mixed || ordered) && column.descending() ? " DESC" : "") + column.nulls()));
		}

		boolean indexable = columns.stream()
			.map(column -> table.columns().get(name(column)))
			.noneMatch(type -> type == null || NOT_INDEXABLE.contains(type));
		// PostgreSQL의 보통 인덱스는 LIKE에 못 쓸 수 있다. 계획이 안 쓰고 있으면 연산자 클래스를 붙인 것을 따로 낸다
		boolean exists = table.indexes().stream().anyMatch(index -> serves(stored(table, index), columns, matched))
				&& (table.clustered() || range == null || !usage.liked.contains(range));
		return columns.isEmpty() || !indexable || exists ? Optional.empty() : Optional.of(columns);
	}

	/**
	 * 등치 조건끼리는 순서가 달라도 같은 범위를 찾으므로, 앞의 matched개는 순서를 보지 않는다.
	 * 나머지는 B-tree를 거꾸로 읽을 수 있어, 방향이 모두 뒤집힌 인덱스도 같은 순서를 준다.
	 */
	private static boolean serves(List<String> index, List<String> columns, int matched) {
		return index.size() >= columns.size()
				&& Set.copyOf(index.subList(0, matched).stream().map(IndexRule::name).toList()).equals(Set.copyOf(columns.subList(0, matched)))
				&& sameOrder(index.subList(matched, columns.size()), columns.subList(matched, columns.size()));
	}

	/** InnoDB의 보조 인덱스는 끝에 기본 키가 붙어 있어, (a) 인덱스가 (a, id) 순서도 준다. */
	private static List<String> stored(TableInfo table, IndexInfo index) {
		if (!table.clustered() || index.name().equals("PRIMARY")) {
			return index.columns();
		}
		return Stream.concat(index.columns().stream(), table.indexes().stream().filter(each -> each.name().equals("PRIMARY"))
				.flatMap(each -> each.columns().stream()).filter(column -> !index.names().contains(column))).toList();
	}

	private static boolean sameOrder(List<String> indexed, List<String> wanted) {
		// NULL 순서를 적은 컬럼은 뒤집어 견주지 않는다
		return indexed.equals(wanted) || indexed.stream()
			.map(column -> column.endsWith(" DESC") ? name(column) : column + " DESC")
			.toList()
			.equals(wanted);
	}

	/** 인덱스를 타기는 하지만, 조건에 맞는 행보다 훨씬 많이 읽고 버린다 */
	private static boolean readsFarMoreThanMatches(AdvisorInput input, PlanRow row) {
		return ("ref".equals(row.accessType()) || "range".equals(row.accessType())) && input.matchingRows() != null
				&& !input.current().isRowsPartial() && input.matchingRows() * 5 < input.current().getRowsExamined();
	}

	static boolean needsIndex(PlanRow row) {
		return row.isFullTableScan() || "index".equals(row.accessType()) || row.extraContains("Using filesort")
				|| row.extraContains("Using temporary")
				|| (row.extraContains("Using where") && row.filtered() != null && row.filtered() < 50);
	}

	/** 서브쿼리가 바깥과 같은 이름을 쓰면 그 순서의 계획 행이 서브쿼리의 것이다. */
	private static Optional<PlanRow> rowOf(List<PlanRow> plan, TableUsage usage, List<TableUsage> usages) {
		if (!usage.derivedJoin.isEmpty()) {
			int before = (int) usages.stream().takeWhile(each -> each != usage).filter(each -> each.alias.equals(usage.alias)).count();
			Optional<PlanRow> own = plan.stream().filter(row -> usage.alias.equalsIgnoreCase(row.table())).skip(before).findFirst();
			if (own.isPresent()) {
				return own;
			}
		}
		return planRow(plan, usage.alias);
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
