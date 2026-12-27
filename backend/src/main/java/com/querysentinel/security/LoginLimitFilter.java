package com.querysentinel.security;

import com.querysentinel.account.LoginLimiter;
import com.querysentinel.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/** 막힌 계정이면 비밀번호를 확인하지 않고 돌려보낸다. */
class LoginLimitFilter extends OncePerRequestFilter {

	/** 로그인을 처리하는 쪽과 같은 방식으로 경로를 본다 */
	private static final PathPatternRequestMatcher LOGIN = PathPatternRequestMatcher.pathPattern("/api/login");

	private final LoginLimiter limiter;

	LoginLimitFilter(LoginLimiter limiter) {
		this.limiter = limiter;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (LOGIN.matches(request) && limiter
			.isBlocked(request.getParameter("username"), request.getRemoteAddr())) {
			Problems.write(response, HttpStatus.TOO_MANY_REQUESTS, LoginLimiter.BLOCKED);
			return;
		}
		chain.doFilter(request, response);
	}

}
