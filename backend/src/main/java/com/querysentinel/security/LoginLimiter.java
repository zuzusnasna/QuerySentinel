package com.querysentinel.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 비밀번호를 연달아 틀리면 잠시 로그인을 막는다. 계정이 하나이고 접속 주소는 프록시 뒤에서 속일 수 있어 전체를 함께 센다.
 * 이미 로그인한 사용자는 영향을 받지 않는다.
 */
@Component
class LoginLimiter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(LoginLimiter.class);

	static final int MAX_FAILURES = 10;

	static final Duration WINDOW = Duration.ofMinutes(1);

	private final Clock clock;

	private int failures;

	private Instant windowEnd = Instant.MIN;

	LoginLimiter() {
		this(Clock.systemUTC());
	}

	LoginLimiter(Clock clock) {
		this.clock = clock;
	}

	synchronized boolean isBlocked() {
		return failures >= MAX_FAILURES && clock.instant().isBefore(windowEnd);
	}

	synchronized void failed() {
		if (!clock.instant().isBefore(windowEnd)) {
			failures = 0;
			windowEnd = clock.instant().plus(WINDOW);
		}
		failures++;
		log.warn("로그인 실패 ({}회째)", failures);
	}

	synchronized void succeeded() {
		failures = 0;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (request.getRequestURI().equals("/api/login") && isBlocked()) {
			writeProblem(response, HttpStatus.TOO_MANY_REQUESTS, "비밀번호를 여러 번 틀렸습니다. 1분 뒤에 다시 시도하세요.");
			return;
		}
		chain.doFilter(request, response);
	}

	static void writeProblem(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write("{\"status\":" + status.value() + ",\"detail\":\"" + detail + "\"}");
	}

}
