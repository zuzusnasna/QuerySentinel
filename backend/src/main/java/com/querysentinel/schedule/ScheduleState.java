package com.querysentinel.schedule;

import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** 정기 점검이 다음 차례로 넘기는 값. 매번 다른 서버가 점검할 수 있어 DB에 둔다. */
@Component
class ScheduleState {

	private final JdbcClient jdbc;

	ScheduleState(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 같은 시각에 깨어난 서버들 가운데 하나만 true를 받는다. 서버 시계가 5초 안으로 맞아야 한다. */
	boolean claim() {
		return jdbc.sql("UPDATE schedule_state SET updated_at = NOW(3) WHERE name = 'check' AND updated_at < NOW(3) - INTERVAL 5 SECOND")
			.update() == 1;
	}

	/** 지난번에 시간만 느려져 경고가 된 쿼리 */
	Set<Long> slowLastTime(long teamId) {
		return StringUtils.commaDelimitedListToSet(read("slow", teamId)).stream().map(Long::valueOf).collect(Collectors.toSet());
	}

	void slowLastTime(long teamId, Set<Long> queryIds) {
		write("slow", teamId, StringUtils.collectionToCommaDelimitedString(queryIds));
	}

	/** 점검을 못 한다고 알린 상태인지 */
	boolean outageAlerted(long teamId) {
		return !read("outage", teamId).isEmpty();
	}

	void outageAlerted(long teamId, boolean alerted) {
		write("outage", teamId, alerted ? "yes" : "");
	}

	private String read(String name, long teamId) {
		return jdbc.sql("SELECT value FROM schedule_state WHERE name = ?")
			.param(name + ":" + teamId)
			.query(String.class)
			.optional()
			.orElse("");
	}

	private void write(String name, long teamId, String value) {
		jdbc.sql("REPLACE INTO schedule_state (name, value, updated_at) VALUES (?, ?, NOW(3))")
			.params(name + ":" + teamId, value)
			.update();
	}

}
