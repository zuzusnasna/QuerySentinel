package com.querysentinel.dashboard;

import com.querysentinel.judge.Status;
import java.time.LocalDateTime;

/** 점검 한 번의 시간과 행 수. 실행하지 못한 점검은 둘 다 null이다. */
record HistoryPoint(Status status, Double execTimeMs, Long rowsExamined, LocalDateTime checkedAt) {
}
