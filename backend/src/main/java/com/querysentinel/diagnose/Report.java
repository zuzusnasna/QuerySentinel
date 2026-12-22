package com.querysentinel.diagnose;

import java.util.List;

/**
 * 진단 결과. 그대로 JSON으로 저장한다.
 * @param basis 인덱스를 판단할 때 본 스키마
 * @param files 읽은 파일 수. DB 진단이면 0
 * @param unsupported 찾았지만 해석하지 못한 쿼리 수
 * @param notes 결과를 읽을 때 알아야 할 한계
 */
record Report(Kind kind, Basis basis, int files, int tables, int queries, int unsupported, List<Finding> findings,
		List<String> notes) {

	int count(String severity) {
		return (int) findings.stream().filter(finding -> finding.severity().name().equals(severity)).count();
	}

	enum Kind {

		DATABASE, PROJECT

	}

	enum Basis {

		/** 연결된 DB의 실제 스키마와 행 수 */
		DATABASE,
		/** 프로젝트 안의 DDL이나 엔티티. 행 수를 모른다 */
		PROJECT

	}

}
