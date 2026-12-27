package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.advisor.StaticReview;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.schema.IndexAnalyzer;
import com.querysentinel.schema.RedundantIndexFinder;
import com.querysentinel.schema.RedundantIndexFinder.Redundant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 쿼리와 상관없이 스키마만 보고 아는 문제. */
final class SchemaFindings {

	private static final int MANY_INDEXES = 8;

	private static final long SMALL_ROWS = 1_000;

	private SchemaFindings() {
	}

	static List<Finding> find(Map<String, TableInfo> schema, Engine engine) {
		boolean postgres = engine == Engine.POSTGRES;
		List<Finding> findings = new ArrayList<>();
		for (TableInfo table : schema.values()) {
			String quoted = "`" + table.name() + "`";
			for (Redundant redundant : RedundantIndexFinder.find(table)) {
				String name = redundant.index().name();
				findings.add(finding(Severity.LOW, "REDUNDANT_INDEX", "다른 인덱스와 겹치는 인덱스입니다", table.name(),
						name + "의 컬럼은 " + redundant.coveredBy().name() + "의 앞부분과 같아, 조회에는 도움이 되지 않고 쓸 때마다 갱신 비용만 듭니다.",
						postgres ? "pg_stat_user_indexes의 idx_scan이 늘지 않는지 본 뒤 지웁니다. 운영 중이면 DROP INDEX CONCURRENTLY를 씁니다."
								: "먼저 숨겨서 느려지는 쿼리가 없는지 본 뒤 지웁니다. 되돌리려면 " + (engine == Engine.MARIADB ? "IGNORED를 NOT IGNORED" : "INVISIBLE을 VISIBLE") + "로 바꿔 실행합니다.",
						postgres ? "DROP INDEX \"" + name + "\"" : engine.showDdl("ALTER TABLE " + quoted + " ALTER INDEX `" + name + "` INVISIBLE")));
			}
			if (!table.columns().isEmpty() && table.indexes().stream().noneMatch(index -> index.name().equals("PRIMARY"))) {
				findings.add(finding(Severity.MEDIUM, "NO_PRIMARY_KEY", "기본 키가 없습니다", table.name(),
						postgres ? "특정 행을 지정해 찾을 수 없고, 논리 복제에서 UPDATE와 DELETE를 보낼 수 없습니다."
								: "InnoDB가 보이지 않는 키를 만들어 저장하므로 특정 행을 지정해 찾을 수 없고, 복제가 느려질 수 있습니다.",
						"행을 구분하는 컬럼을 기본 키로 정합니다. 없으면 자동 증가 컬럼을 추가합니다.", null));
			}
			if (table.indexes().size() >= MANY_INDEXES) {
				findings.add(finding(Severity.LOW, "MANY_INDEXES", "인덱스가 많습니다", table.name(),
						"인덱스가 " + table.indexes().size() + "개라 INSERT, UPDATE, DELETE마다 모두 갱신해야 합니다.",
						"인덱스 화면에서 감시 쿼리가 쓰지 않는 인덱스를 확인해 정리합니다.", null));
			}
			references(table, schema, findings, engine);
		}
		return findings;
	}

	/** DB 사용 통계에서 읽힌 적이 없는 인덱스. 지우는 문장은 인덱스 점검 화면과 같이 되돌릴 수 있는 것부터 권한다. */
	static List<Finding> unused(List<IndexAnalyzer.Unused> unused, Engine engine) {
		return unused.stream()
			.map(index -> finding(Severity.LOW, "UNUSED_INDEX", "쓰인 기록이 없는 인덱스입니다", index.table().toLowerCase(Locale.ROOT),
					"`" + index.name() + "`는 DB 사용 통계에 읽은 기록이 없습니다. 쓸 때마다 갱신 비용만 들 수 있습니다.",
					"통계를 모은 기간과 복제본의 사용 여부를 확인한 뒤 " + (engine.isMysql() ? "먼저 숨겨 보고 지웁니다." : "지웁니다."),
					engine == Engine.POSTGRES ? "DROP INDEX \"" + index.name() + "\""
							: engine.isIndexOnly() ? engine.ddl("ALTER TABLE `" + index.table() + "` DROP INDEX `" + index.name() + "`").getFirst()
							: engine.showDdl("ALTER TABLE `" + index.table() + "` ALTER INDEX `" + index.name() + "` INVISIBLE")))
			.toList();
	}

	/** {@code user_id}처럼 다른 테이블을 가리키는데 인덱스가 없는 컬럼 */
	private static void references(TableInfo table, Map<String, TableInfo> schema, List<Finding> findings, Engine engine) {
		if (table.estimatedRows() != StaticReview.UNKNOWN_ROWS && table.estimatedRows() < SMALL_ROWS) {
			return;
		}
		for (String column : table.columns().keySet()) {
			if (!column.endsWith("_id") || table.indexes().stream().anyMatch(index -> index.columns().getFirst().equals(column))) {
				continue;
			}
			String target = column.substring(0, column.length() - 3);
			if (List.of(target, target + "s", target + "es", target.replaceFirst("y$", "ies")).stream().noneMatch(schema::containsKey)) {
				continue;
			}
			findings.add(finding(Severity.LOW, "REFERENCE_WITHOUT_INDEX", "다른 테이블을 가리키는 컬럼에 인덱스가 없습니다", table.name(),
					column + "로 찾거나 조인하면 " + table.name() + " 전체를 읽습니다."
							+ (engine == Engine.POSTGRES ? " PostgreSQL은 외래 키에 인덱스를 자동으로 만들지 않아, 가리키는 행을 지울 때도 전체를 읽습니다." : ""), "이 컬럼으로 찾거나 조인하는 쿼리가 있으면 인덱스를 추가합니다.",
					engine.showDdl(StaticReview.createIndex(table, List.of(column)))));
		}
	}

	private static Finding finding(Severity severity, String code, String title, String table, String reason, String fix, String ddl) {
		return new Finding(severity, code, title, table, null, reason, fix, ddl, null, List.of(), 0);
	}

}
