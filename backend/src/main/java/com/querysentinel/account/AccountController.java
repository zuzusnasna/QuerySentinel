package com.querysentinel.account;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.team.TeamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountController {

	private final AccountService service;

	private final LoginLimiter limiter;

	private final TeamService teams;

	private final QsProperties.Sso sso;

	AccountController(AccountService service, LoginLimiter limiter, TeamService teams,
			QsProperties properties) {
		this.teams = teams;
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
							account.isSso(), null, teams.name(account.getTeamId())))
					.orElseGet(this::signedOut);
	}

	private Session signedOut() {
		return new Session(false, null, null, false, false, sso.isEnabled() ? sso.name() : null, null);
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

	/** 아이디 순으로 50건씩 준다. @param after 앞 쪽의 마지막 아이디 */
	@GetMapping("/api/users")
	List<AccountResponse> list(@AuthenticationPrincipal LoginUser actor, @RequestParam(required = false) Long teamId,
			@RequestParam(defaultValue = "") String search, @RequestParam(required = false) Boolean pending,
			@RequestParam(defaultValue = "") String after) {
		Map<Long, String> names = teams.names();
		return service.search(actor, teamId, search, pending, after)
			.stream()
			.map(account -> AccountResponse.from(account, names.get(account.getTeamId())))
			.toList();
	}

	@PostMapping("/api/users")
	@ResponseStatus(HttpStatus.CREATED)
	AccountResponse create(@AuthenticationPrincipal LoginUser actor, @Valid @RequestBody NewAccount request) {
		Account account = service.create(actor, request.username(), request.password(), request.role(), request.teamId());
		return respond(actor, account);
	}

	@PutMapping("/api/users/{id}")
	AccountResponse change(@AuthenticationPrincipal LoginUser actor, @PathVariable long id,
			@Valid @RequestBody AccountChange request) {
		return respond(actor, service.change(actor, id, request.role(), request.active(), request.teamId()));
	}

	private AccountResponse respond(LoginUser actor, Account account) {
		String team = teams.name(account.getTeamId());
		AuditLog.note(account.getUsername() + " " + account.getRole() + (account.isActive() ? "" : " 중지")
				+ (account.getTeamId() == actor.getTeamId() ? "" : " (" + team + ")"));
		return AccountResponse.from(account, team);
	}

	@PostMapping("/api/users/{id}/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void resetPassword(@AuthenticationPrincipal LoginUser actor, @PathVariable long id, @Valid @RequestBody NewPassword request) {
		AccountService.PasswordReset reset = service.resetPassword(actor, id, request.password());
		AuditLog.note(reset.username() + (reset.revokedTokens() == 0 ? "" : ", 토큰 " + reset.revokedTokens() + "개 폐기"));
	}

	/** @param ssoName 로그인하기 전이고 SSO를 쓸 수 있을 때, 버튼에 적을 이름 */
	record Session(boolean authenticated, String username, Role role, boolean mustChangePassword, boolean sso,
			String ssoName, String teamName) {
	}

	record PasswordChange(@NotBlank String current, @NotBlank String next) {
	}

	record NewAccount(@NotBlank String username, @NotBlank String password, @NotNull Role role,
			Long teamId) {
	}

	record AccountChange(@NotNull Role role, @NotNull Boolean active, Long teamId) {
	}

	record NewPassword(@NotBlank String password) {
	}

	record AccountResponse(long id, String username, Role role, boolean active, boolean mustChangePassword,
			boolean sso, boolean pending, LocalDateTime createdAt, LocalDateTime lastLoginAt, long teamId,
			String teamName) {

		static AccountResponse from(Account account, String teamName) {
			return new AccountResponse(account.getId(), account.getUsername(), account.getRole(), account.isActive(),
					account.isMustChangePassword(), account.isSso(), account.isPending(), account.getCreatedAt(),
					account.getLastLoginAt(), account.getTeamId(), teamName);
		}

	}

}
