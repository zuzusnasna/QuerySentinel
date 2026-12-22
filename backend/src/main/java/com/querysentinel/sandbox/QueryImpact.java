package com.querysentinel.sandbox;

import com.querysentinel.judge.Status;
import com.querysentinel.judge.Verdict;

/** 수정안의 인덱스가 다른 감시 쿼리에 준 변화. 샌드박스에서 잰 값이다. */
public record QueryImpact(long queryId, String name, Status status, double beforeMs, double afterMs, long beforeRows,
		long afterRows) {

	/** 실행 계획과 조회 행 수가 그대로면, 시간 차이는 새 인덱스가 아니라 측정 잡음이다. */
	static Status effectOf(Verdict verdict) {
		return verdict.planChanged() || verdict.rowsRatio() > 1 ? verdict.status() : Status.OK;
	}

}
