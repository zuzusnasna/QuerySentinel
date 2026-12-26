package com.querysentinel.account;

import com.querysentinel.audit.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 자기 팀의 API 토큰 관리. 관리 권한부터 쓸 수 있다. */
@RestController
@RequestMapping("/api/tokens")
class ApiTokenController {

	private final ApiTokens tokens;

	ApiTokenController(ApiTokens tokens) {
		this.tokens = tokens;
	}

	@GetMapping
	List<ApiTokens.Entry> list(@AuthenticationPrincipal LoginUser actor) {
		return tokens.list(actor.getTeamId());
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ApiTokens.Issued issue(@AuthenticationPrincipal LoginUser actor, @Valid @RequestBody NewToken request) {
		AuditLog.note(request.name().strip());
		return tokens.issue(actor.getTeamId(), request.name().strip(), actor.getUsername());
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revoke(@AuthenticationPrincipal LoginUser actor, @PathVariable long id) {
		AuditLog.note(tokens.revoke(actor.getTeamId(), id));
	}

	record NewToken(@NotBlank @Size(max = 30) String name) {
	}

}
