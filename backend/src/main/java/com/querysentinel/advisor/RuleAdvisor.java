package com.querysentinel.advisor;

import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

		// 복구할 인덱스와 새 인덱스가 같은 컬럼이면 먼저 나온 복구안만 남긴다
		Map<String, Draft> unique = new LinkedHashMap<>();
		for (Draft draft : drafts) {
			String columns = indexedColumns(draft.ddl());
			unique.putIfAbsent(columns + "|" + draft.rewrittenSql() + "|" + draft.cacheGuide(), draft);
		}
		return List.copyOf(unique.values());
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
