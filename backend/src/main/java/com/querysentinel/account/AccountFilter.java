package com.querysentinel.account;

import com.querysentinel.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 중지하거나 역할을 바꾼 계정이 남은 세션으로 계속 일하지 못하게, 요청마다 지금 계정과 비교한다. */
public class AccountFilter extends OncePerRequestFilter {

	/** 임시 비밀번호를 바꾸기 전에도 쓸 수 있는 주소 */
	private static final Set<String> BEFORE_PASSWORD_CHANGE = Set.of("/api/session", "/api/account/password",
			"/api/login", "/api/logout");

	private final AccountService accounts;

	public AccountFilter(AccountService accounts) {
		this.accounts = accounts;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/api/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Authentication login = SecurityContextHolder.getContext().getAuthentication();
		if (login == null || login instanceof AnonymousAuthenticationToken) {
			chain.doFilter(request, response);
			return;
		}
		Optional<Account> account = login.getPrincipal() instanceof LoginUser user ? accounts.current(user)
				: Optional.empty();
		if (account.isEmpty()) {
			SecurityContextHolder.clearContext();
			if (request.getSession(false) != null) {
				request.getSession(false).invalidate();
			}
		}
		else if (account.get().isMustChangePassword() && !BEFORE_PASSWORD_CHANGE.contains(request.getRequestURI())) {
			Problems.write(response, HttpStatus.FORBIDDEN, "임시 비밀번호를 먼저 바꾸세요.");
			return;
		}
		chain.doFilter(request, response);
	}

}
