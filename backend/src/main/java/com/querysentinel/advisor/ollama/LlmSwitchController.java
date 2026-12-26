package com.querysentinel.advisor.ollama;

import com.querysentinel.audit.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 모든 팀이 함께 쓰는 설정이라 운영 권한만 바꿀 수 있다(SecurityConfig). */
@RestController
@RequestMapping("/api/llm")
class LlmSwitchController {

	private final LlmSwitch llm;

	LlmSwitchController(LlmSwitch llm) {
		this.llm = llm;
	}

	@GetMapping
	LlmSwitch.State state() {
		return llm.state();
	}

	@PutMapping
	LlmSwitch.State turn(@Valid @RequestBody Turn request) {
		AuditLog.note(request.enabled() ? "켬" : "끔");
		return llm.turn(request.enabled());
	}

	record Turn(@NotNull Boolean enabled) {
	}

}
