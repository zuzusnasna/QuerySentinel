package com.querysentinel.sandbox;

import com.querysentinel.judge.Status;
import java.util.List;

/** 샌드박스를 바꾸기 전후에 감시 쿼리 하나를 잰 값과 그 이유. 바꾼 뒤 실행하지 못했으면 after가 null이다. */
public record QueryImpact(long queryId, String name, Status status, double beforeMs, Double afterMs, long beforeRows,
		Long afterRows, List<String> reasons) {
}
