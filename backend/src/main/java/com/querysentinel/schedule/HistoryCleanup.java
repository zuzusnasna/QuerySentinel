package com.querysentinel.schedule;

import com.querysentinel.common.QsProperties;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 보관 기간이 지난 점검 이력을 지운다. 기준 측정과 쿼리별 마지막 점검, 수정안과 검증 기록은 남긴다. */
@Component
class HistoryCleanup {

	private static final Logger log = LoggerFactory.getLogger(HistoryCleanup.class);

	private final JdbcClient jdbc;

	private final int retentionDays;

	private final int auditRetentionDays;

	HistoryCleanup(JdbcClient jdbc, QsProperties properties) {
		this.jdbc = jdbc;
		this.retentionDays = properties.schedule().retentionDays();
		this.auditRetentionDays = properties.schedule().auditRetentionDays();
	}

	@Scheduled(cron = "0 30 3 * * *", zone = "Asia/Seoul")
	@Transactional
	public void run() {
		if (auditRetentionDays > 0) {
			int audits = jdbc.sql("DELETE FROM audit_log WHERE at < ?")
				.param(LocalDateTime.now().minusDays(auditRetentionDays))
				.update();
			log.info("오래된 작업 기록 정리: {}건", audits);
		}
		if (retentionDays <= 0) {
			return;
		}
		LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays);
		int checks = jdbc.sql("""
				DELETE old FROM check_result old
				JOIN (SELECT query_id, MAX(id) AS last_id FROM check_result GROUP BY query_id) latest
				  ON latest.query_id = old.query_id AND old.id < latest.last_id
				WHERE old.checked_at < :cutoff""").param("cutoff", cutoff).update();
		int measurements = jdbc.sql("""
				DELETE m FROM measurement m LEFT JOIN check_result c ON c.current_id = m.id
				WHERE m.kind = 'CURRENT' AND m.measured_at < :cutoff AND c.id IS NULL""").param("cutoff", cutoff).update();
		log.info("오래된 이력 정리: 점검 {}건, 측정 {}건", checks, measurements);
	}

}
