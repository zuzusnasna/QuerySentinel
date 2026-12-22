package com.querysentinel.schedule;

import com.querysentinel.judge.Status;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 쿼리마다 마지막으로 알린 상태. 전송에 실패했거나 사람이 먼저 점검했어도 변화를 놓치지 않게 따로 저장한다. */
@Component
class AlertState {

	private final JdbcClient jdbc;

	AlertState(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 한 번도 알리지 않은 쿼리는 들어 있지 않다. */
	Map<Long, Status> all() {
		Map<Long, Status> states = new HashMap<>();
		jdbc.sql("SELECT query_id, status FROM alert_state")
			.query((rs, row) -> states.put(rs.getLong("query_id"), Status.valueOf(rs.getString("status"))))
			.list();
		return states;
	}

	@Transactional
	public void delivered(List<AlertSender.Change> changes) {
		for (AlertSender.Change change : changes) {
			jdbc.sql("REPLACE INTO alert_state (query_id, status) VALUES (?, ?)")
				.params(change.queryId(), change.after().name())
				.update();
		}
	}

}
