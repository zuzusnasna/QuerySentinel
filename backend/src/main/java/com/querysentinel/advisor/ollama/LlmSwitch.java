package com.querysentinel.advisor.ollama;

import com.querysentinel.common.QsProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 로컬 LLM을 쓸지. 화면에서 바꾸면 다시 시작하지 않아도 모든 서버에 바로 적용되고, 바꾼 적이 없으면 QS_LLM_ENABLED를 따른다. */
@Component
public class LlmSwitch {

	/** @param problem 켜져 있지만 지금 물을 수 없으면 그 이유 */
	public record State(boolean enabled, String model, String problem) {
	}

	private static final String NAME = "llm.enabled";

	private final JdbcClient jdbc;

	private final OllamaClient ollama;

	private final QsProperties.Llm defaults;

	LlmSwitch(JdbcClient jdbc, OllamaClient ollama, QsProperties properties) {
		this.jdbc = jdbc;
		this.ollama = ollama;
		this.defaults = properties.llm();
	}

	public boolean isOn() {
		return jdbc.sql("SELECT value FROM service_setting WHERE name = ?")
			.param(NAME)
			.query(String.class)
			.optional()
			.map(Boolean::parseBoolean)
			.orElse(defaults.enabled());
	}

	public State turn(boolean on) {
		jdbc.sql("INSERT INTO service_setting (name, value) VALUES (?, ?) ON DUPLICATE KEY UPDATE value = VALUES(value)")
			.params(NAME, String.valueOf(on))
			.update();
		return state();
	}

	public State state() {
		boolean on = isOn();
		return new State(on, defaults.model(), on ? ollama.problem() : null);
	}

}
