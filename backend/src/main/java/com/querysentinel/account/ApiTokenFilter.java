package com.querysentinel.account;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authorization: Bearer 토큰을 확인한다. 쓸 수 없는 토큰은 여기서 끝낸다. 한 주소에서 연달아 틀리면 그 주소의 실패를 더
 * 세지도 기록하지도 않고 429로 돌려보낸다. 쓸 수 있는 토큰은 막지 않는다. 256비트 난수라 추측할 수 없고, 막으면 주소를
 * 함께 쓰는 다른 CI가 멈추기 때문이다.
 */
public class ApiTokenFilter extends OncePerRequestFilter {

	private static final String BEARER = "Bearer ";

	private final ApiTokens tokens;

	private final AuditLog audit;

	private final LoginLimiter limiter;

	public ApiTokenFilter(ApiTokens tokens, LoginLimiter limiter, AuditLog audit) {
		this.limiter = limiter;
		this.tokens = tokens;
		this.audit = audit;
	}

	/**
	 * 우리 토큰을 들고 온 /api 요청인지. 이런 요청은 로그인 세션을 보지 않는다. 앞단의 인증 프록시가 붙이는 다른 Bearer
	 * 헤더는 건드리지 않는다.
	 */
	public static boolean carriesToken(HttpServletRequest request) {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		return request.getRequestURI().startsWith("/api/") && header != null
				&& header.regionMatches(true, 0, BEARER, 0, BEARER.length())
				&& header.startsWith(ApiTokens.PREFIX, BEARER.length());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String token = request.getHeader(HttpHeaders.AUTHORIZATION).substring(BEARER.length()).strip();
		ApiTokens.Found found = tokens.find(token).orElse(null);
		if (found == null || found.problem() != null) {
			reject(request, response, found);
			return;
		}
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(found.user(), null,
				List.of(new SimpleGrantedAuthority("ROLE_CI"))));
		SecurityContextHolder.setContext(context);
		chain.doFilter(request, response);
	}

	/** @param found 모르는 토큰이면 null */
	private void reject(HttpServletRequest request, HttpServletResponse response, ApiTokens.Found found)
			throws IOException {
		String address = request.getRemoteAddr();
		if (limiter.isTokenBlocked(address)) {
			Problems.write(response, HttpStatus.TOO_MANY_REQUESTS, "토큰을 여러 번 틀렸습니다. 1분 뒤에 다시 시도하세요.");
			return;
		}
		limiter.tokenFailed(address);
		// 모르는 값은 남기지 않는다. 아무나 작업 기록을 채울 수 있기 때문이다
		if (found != null) {
			String action = request.getMethod() + " " + request.getRequestURI();
			// 작업 기록의 action 칸은 100자다
			audit.record(found.teamId(), found.user().getName(), action.substring(0, Math.min(action.length(), 100)),
					found.problem(), HttpStatus.UNAUTHORIZED.value(), address);
		}
		Problems.write(response, HttpStatus.UNAUTHORIZED, "토큰이 맞지 않거나 쓸 수 없습니다(폐기, 만료, 발급한 계정의 권한).");
	}

}
