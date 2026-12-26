package com.querysentinel.common;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 검증·시험·LLM 요청 가운데 기다리거나 도는 것의 수. 읽을 때마다 도구 DB를 세므로, 서버가 여러 대면 모두 같은 값이다. */
@Component
class JobMetrics implements MeterBinder {

	private final JdbcClient jdbc;

	JobMetrics(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		for (String kind : List.of("verification", "experiment", "llm")) {
			String table = kind.equals("llm") ? "llm_request" : kind;
			for (String status : List.of("PENDING", "RUNNING")) {
				Gauge.builder("querysentinel.jobs", () -> jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE status = ?")
						.param(status)
						.query(Long.class)
						.single())
					.tags("kind", kind, "status", status.toLowerCase(java.util.Locale.ROOT))
					.register(registry);
			}
		}
	}

}
