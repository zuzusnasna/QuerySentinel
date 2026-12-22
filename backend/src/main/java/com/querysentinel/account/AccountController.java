package com.querysentinel.account;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountController {

	private final AccountService service;

	private final LoginLimiter limiter;

	private final QsProperties.Sso sso;

	AccountController(AccountService service, LoginLimiter limiter, QsProperties properties) {
		this.sso = properties.sso();
		this.service = service;
		this.limiter = limiter;
	}

	/** 화면이 로그인 창을 띄울지, 어떤 버튼을 보일지 정한다. 이 응답에 CSRF 쿠키도 함께 실린다. */
	@GetMapping("/api/session")
	Session session(@AuthenticationPrincipal LoginUser user) {
		return user == null ? signedOut()
				: service.current(user)
					.map(account -> new Session(true, account.getUsername(), account.getRole(), account.isMustChangePassword(),
							account.isSso(), null))
					.orElseGet(this::signedOut);
	}

	private Session signedOut() {
		return new Session(false, null, null, false, false, sso.isEnabled() ? sso.name() : null);
	}

	/** 바꾸면 이 계정으로 로그인한 모든 세션이 끊긴다. */
	@PostMapping("/api/account/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void changePassword(@Valid @RequestBody PasswordChange request, Principal principal,
			HttpServletRequest http) {
		if (limiter.isBlocked(principal.getName(), http.getRemoteAddr())) {
			throw ApiException.tooManyRequests(LoginLimiter.BLOCKED);
		}
		if (!service.changeOwnPassword(principal.getName(), request.current(), request.next())) {
			limiter.failed(principal.getName(), http.getRemoteAddr());
			throw ApiException.badRequest("지금 비밀번호가 맞지 않습니다.");
		}
	}

	@GetMapping("/api/users")
	List<AccountResponse> list() {
		return service.findAll().stream().map(AccountResponse::from).toList();
	}

	@PostMapping("/api/users")
	@ResponseStatus(HttpStatus.CREATED)
	AccountResponse create(@Valid @RequestBody NewAccount request) {
		Account account = service.create(request.username(), request.password(), request.role());
		AuditLog.note(account.getUsername() + " " + account.getRole());
		return AccountResponse.from(account);
	}

	@PutMapping("/api/users/{id}")
	AccountResponse change(@PathVariable long id, @Valid @RequestBody AccountChange request) {
		Account account = service.change(id, request.role(), request.active());
		AuditLog.note(account.getUsername() + " " + account.getRole() + (account.isActive() ? "" : " 중지"));
		return AccountResponse.from(account);
	}

	@PostMapping("/api/users/{id}/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void resetPassword(@PathVariable long id, @Valid @RequestBody NewPassword request) {
		AuditLog.note(service.resetPassword(id, request.password()).getUsername());
	}

	/** @param ssoName 로그인하기 전이고 SSO를 쓸 수 있을 때, 버튼에 적을 이름 */
	record Session(boolean authenticated, String username, Role role, boolean mustChangePassword, boolean sso,
			String ssoName) {
	}

	record PasswordChange(@NotBlank String current, @NotBlank String next) {
	}

	record NewAccount(@NotBlank String username, @NotBlank String password, @NotNull Role role) {
	}

	record AccountChange(@NotNull Role role, @NotNull Boolean active) {
	}

	record NewPassword(@NotBlank String password) {
	}

	record AccountResponse(long id, String username, Role role, boolean active, boolean mustChangePassword,
			boolean sso, boolean pending, LocalDateTime createdAt, LocalDateTime lastLoginAt) {

		static AccountResponse from(Account account) {
			return new AccountResponse(account.getId(), account.getUsername(), account.getRole(), account.isActive(),
					account.isMustChangePassword(), account.isSso(), account.isPending(), account.getCreatedAt(), account.getLastLoginAt());
		}

	}

}
