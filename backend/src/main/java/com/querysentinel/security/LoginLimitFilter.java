package com.querysentinel.security;

import com.querysentinel.account.LoginLimiter;
import com.querysentinel.common.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/** 막힌 계정이면 비밀번호를 확인하지 않고 돌려보낸다. */
class LoginLimitFilter extends OncePerRequestFilter {

	private final LoginLimiter limiter;

	LoginLimitFilter(LoginLimiter limiter) {
		this.limiter = limiter;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (request.getRequestURI().equals("/api/login") && limiter
			.isBlocked(request.getParameter("username"), request.getRemoteAddr())) {
			Problems.write(response, HttpStatus.TOO_MANY_REQUESTS, LoginLimiter.BLOCKED);
			return;
		}
		chain.doFilter(request, response);
	}

}
