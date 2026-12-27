package com.querysentinel.account;

import com.querysentinel.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/** 중지하거나 역할을 바꾼 계정이 남은 세션으로 계속 일하지 못하게, 요청마다 지금 계정과 비교한다. */
public class AccountFilter extends OncePerRequestFilter {

	/** 임시 비밀번호를 바꾸기 전에도 쓸 수 있는 주소 */
	private static final Set<String> BEFORE_PASSWORD_CHANGE = Set.of("/api/session", "/api/account/password",
			"/api/login", "/api/logout");

	private static final Duration MAX_SSO_SESSION = Duration.ofHours(12);

	/** 인가 규칙처럼 디코딩한 경로로 본다. 주소의 글자 그대로 비교하면 /%61pi/로 검사를 건너뛴다 */
	private static final PathPatternRequestMatcher API = PathPatternRequestMatcher.pathPattern("/api/**");

	private static final PathPatternRequestMatcher METRICS = PathPatternRequestMatcher.pathPattern("/actuator/metrics/**");

	private final AccountService accounts;

	public AccountFilter(AccountService accounts) {
		this.accounts = accounts;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		// 지표도 로그인으로 보호하므로, 중지하거나 권한을 낮춘 계정의 남은 세션을 여기서도 막는다
		return !API.matches(request) && !METRICS.matches(request);
	}

	/** 회사에서 막은 사람이 계속 쓰지 못하게, SSO로 들어온 로그인은 쓰고 있어도 12시간마다 다시 확인한다. */
	private static boolean isTooOld(Authentication login, HttpSession session) {
		return login.getPrincipal() instanceof SsoUser && session != null
				&& System.currentTimeMillis() - session.getCreationTime() > MAX_SSO_SESSION.toMillis();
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
		if (account.isEmpty() || isTooOld(login, request.getSession(false))) {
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
