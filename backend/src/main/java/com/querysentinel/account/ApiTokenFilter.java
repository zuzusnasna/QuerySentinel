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

/** Authorization: Bearer 토큰을 확인한다. 틀리거나 폐기한 토큰은 여기서 끝낸다. */
public class ApiTokenFilter extends OncePerRequestFilter {

	private static final String BEARER = "Bearer ";

	private final ApiTokens tokens;

	private final AuditLog audit;

	public ApiTokenFilter(ApiTokens tokens, AuditLog audit) {
		this.tokens = tokens;
		this.audit = audit;
	}

	/** 토큰을 들고 온 /api 요청인지. 이런 요청은 로그인 세션을 보지 않는다. */
	public static boolean carriesToken(HttpServletRequest request) {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		return request.getRequestURI().startsWith("/api/") && header != null
				&& header.regionMatches(true, 0, BEARER, 0, BEARER.length());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String token = request.getHeader(HttpHeaders.AUTHORIZATION).substring(BEARER.length()).strip();
		ApiTokens.Found found = tokens.find(token).orElse(null);
		if (found == null || found.revoked()) {
			// 모르는 값은 남기지 않는다. 아무나 작업 기록을 채울 수 있기 때문이다
			if (found != null) {
				String action = request.getMethod() + " " + request.getRequestURI();
				// 작업 기록의 action 칸은 100자다
				audit.record(found.teamId(), found.user().getName(), action.substring(0, Math.min(action.length(), 100)), "폐기한 토큰",
						HttpStatus.UNAUTHORIZED.value(), request.getRemoteAddr());
			}
			Problems.write(response, HttpStatus.UNAUTHORIZED, "토큰이 맞지 않거나 폐기됐습니다.");
			return;
		}
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(found.user(), null,
				List.of(new SimpleGrantedAuthority("ROLE_CI"))));
		SecurityContextHolder.setContext(context);
		chain.doFilter(request, response);
	}

}
