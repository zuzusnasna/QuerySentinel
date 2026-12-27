package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.sf.jsqlparser.statement.select.PlainSelect;
import org.springframework.stereotype.Component;

/** EXPLAIN, 스키마, 쿼리 구조를 보고 수정안을 만든다. 효과가 있는지는 샌드박스 실측이 정한다. */
@Component
class RuleAdvisor {

	List<Draft> advise(AdvisorInput given) {
		AdvisorInput input = new AdvisorInput(given.sql(), ConditionScan.trusted(SelectParser.parse(given.sql()).select(), given.schema()),
				given.baseline(), given.current(), given.matchingRows());
		List<Draft> drafts = new ArrayList<>(IndexRule.restoreMissing(input));
		var rewrite = RewriteRule.unwrapConditions(input);
		rewrite.ifPresent(drafts::add);
		RewriteRule.deferDeepOffset(input).ifPresent(drafts::add);
		OrRule.advise(input).ifPresent(drafts::add);
		SubqueryRule.joinAggregates(input).ifPresent(drafts::add);
		SubqueryRule.correlateAggregates(input).ifPresent(drafts::add);
		SubqueryRule.latestPerGroup(input).ifPresent(drafts::add);
		StructureRule.simplify(input).ifPresent(drafts::add);
		var usages = QueryShapeAnalyzer.analyze(SelectParser.parse(input.sql()).select(), input.schema());
		// 테이블이 하나면 재작성안이 인덱스까지 함께 낼 때가 있다
		if (rewrite.map(Draft::ddl).isEmpty() || usages.size() > 1) {
			drafts.addAll(IndexRule.addMissing(input, usages));
		}
		// 인덱스나 재작성으로 읽는 행을 줄일 수 있으면 그쪽이 먼저다. 캐싱은 원인을 가릴 뿐이다
		if (drafts.isEmpty() || aggregatesWholeTable(input.sql())) {
			CacheRule.suggest(input).ifPresent(drafts::add);
		}

		drafts.addAll(bothTables(input, drafts));
		// 캐싱 뒤에 더해, 함수 인덱스를 지원하지 않는 DB에서 걸러도 캐싱 안내가 남게 한다
		FunctionIndexRule.advise(input, rewrite, usages).ifPresent(drafts::add);

		// 복구할 인덱스와 새 인덱스가 같은 컬럼이면 먼저 나온 복구안만 남긴다
		Map<String, Draft> unique = new LinkedHashMap<>();
		for (Draft draft : withIndexedRewrites(input, drafts)) {
			String columns = indexedColumns(draft.ddl());
			unique.putIfAbsent(columns + "|" + draft.rewrittenSql() + "|" + draft.cacheGuide(), draft);
		}
		return List.copyOf(unique.values());
	}

	/** 재작성만으로는 인덱스가 모자라 효과가 없을 수 있어, 바꾼 쿼리에 맞는 인덱스를 함께 낸 안도 실측에 올린다. */
	private static List<Draft> withIndexedRewrites(AdvisorInput input, List<Draft> drafts) {
		return drafts.stream().flatMap(draft -> Stream.concat(Stream.of(draft), indexed(input, draft).stream())).toList();
	}

	private static Optional<Draft> indexed(AdvisorInput input, Draft draft) {
		if (draft.ddl() != null || draft.rewrittenSql() == null) {
			return Optional.empty();
		}
		var usages = QueryShapeAnalyzer.analyze(SelectParser.parse(draft.rewrittenSql()).select(), input.schema());
		// 상관 서브쿼리처럼 테이블이 더 있어도, 조건으로 거르는 테이블이 하나면 그 인덱스를 낸다
		var filtered = usages.stream().filter(TableUsage::hasFilter).toList();
		if (filtered.isEmpty() || filtered.size() > 2 || filtered.stream().map(usage -> usage.table).distinct().count() != filtered.size()) {
			return Optional.empty();
		}
		List<String> statements = filtered.stream().flatMap(usage -> {
			TableInfo table = input.schema().get(usage.table);
			return table == null ? Stream.<String>empty() : IndexRule.candidate(table, usage, true).stream().map(columns -> {
				String ddl = IndexDdl.create(table, columns);
				return table.clustered() ? ddl : IndexDdl.forPostgresLike(ddl, draft.rewrittenSql(), table);
			});
		}).toList();
		// 테이블이 둘이면 둘 다 만들 인덱스가 있을 때만 낸다
		return statements.size() != filtered.size() ? Optional.empty() : Optional.of(draft.withDdl(String.join(";\n", statements)));
	}

	/** 조인이나 UNION은 두 테이블에 인덱스가 다 있어야 빨라지기도 하므로, 테이블마다 처음 낸 인덱스를 둘씩 묶은 안도 실측에 올린다. */
	private static List<Draft> bothTables(AdvisorInput input, List<Draft> drafts) {
		SuggestionGuard guard = new SuggestionGuard();
		Map<String, Draft> first = new LinkedHashMap<>();
		drafts.stream()
			.filter(draft -> draft.ruleCode().equals("ADD_INDEX"))
			.forEach(draft -> first.putIfAbsent(guard.indexedTable(draft.ddl()), draft));
		List<Draft> each = first.values().stream().limit(3).toList();
		List<Draft> pairs = new ArrayList<>();
		for (int i = 0; i < each.size(); i++) {
			for (Draft other : each.subList(i + 1, each.size())) {
				pairs.add(new Draft("ADD_INDEXES", Type.INDEX, each.get(i).ddl() + ";\n" + other.ddl(), null, null,
						"두 테이블에 인덱스가 함께 있어야 읽는 행이 줄 수 있습니다. " + each.get(i).rationale() + " " + other.rationale(),
						RowPrediction.describe(input, null), null));
			}
		}
		return pairs;
	}

	/** 조건 없이 전체를 집계하는 쿼리는 인덱스가 있어도 모든 행을 읽는다. */
	private static boolean aggregatesWholeTable(String sql) {
		return SelectParser.parse(sql).select() instanceof PlainSelect select && select.getWhere() == null
				&& select.getGroupBy() != null;
	}

	/** 인덱스 이름만 다르고 테이블과 컬럼이 같은 문장을 같은 것으로 보기 위한 값 */
	private static String indexedColumns(String ddl) {
		int on = ddl == null ? -1 : ddl.indexOf(" ON ");
		return on < 0 ? String.valueOf(ddl) : ddl.substring(on);
	}

}
