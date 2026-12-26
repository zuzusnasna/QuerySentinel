package com.querysentinel.account;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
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

	private static final int DEFAULT_DAYS = 90;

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
		boolean forever = Boolean.TRUE.equals(request.neverExpires());
		if (forever && request.expiresInDays() != null) {
			throw ApiException.badRequest("만료 기간과 무기한 중 하나만 고르세요.");
		}
		String name = request.name().strip();
		AuditLog.note(forever ? name + " (무기한)" : name);
		int days = request.expiresInDays() == null ? DEFAULT_DAYS : request.expiresInDays();
		return tokens.issue(actor.getTeamId(), name, actor.getUsername(), forever ? null : Duration.ofDays(days));
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revoke(@AuthenticationPrincipal LoginUser actor, @PathVariable long id) {
		AuditLog.note(tokens.revoke(actor.getTeamId(), id));
	}

	/** @param expiresInDays 비우면 90일. 만료 없이 쓰려면 neverExpires를 true로 준다 */
	record NewToken(@NotBlank @Size(max = 30) String name, @Min(1) @Max(365) Integer expiresInDays,
			Boolean neverExpires) {
	}

}
