package com.querysentinel.audit;

import com.querysentinel.team.TeamMember;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/** 로그인한 사용자나 API 토큰이 상태를 바꾸려 한 요청과 데이터 내보내기를 결과와 함께 남긴다. 로그인은 SecurityConfig가 남긴다. */
public class AuditFilter extends OncePerRequestFilter {

	private static final PathPatternRequestMatcher API = PathPatternRequestMatcher.pathPattern("/api/**");

	private static final PathPatternRequestMatcher EXPORT = PathPatternRequestMatcher.pathPattern("/api/dataset/export");

	private static final int MAX_ACTION = 100;

	private final AuditLog auditLog;

	public AuditFilter(AuditLog auditLog) {
		this.auditLog = auditLog;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !API.matches(request) || (request.getMethod().equals("GET") && !EXPORT.matches(request));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Authentication login = SecurityContextHolder.getContext().getAuthentication();
		if (login == null || login instanceof AnonymousAuthenticationToken) {
			chain.doFilter(request, response);
			return;
		}
		try {
			chain.doFilter(request, response);
		}
		finally {
			record(login, request, response.getStatus());
		}
	}

	private void record(Authentication login, HttpServletRequest request, int status) {
		Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
		String path = request.getRequestURI();
		String action = request.getMethod() + " " + (pattern == null ? path : pattern);
		Object note = request.getAttribute(AuditLog.NOTE);
		String target = pattern == null || pattern.toString().equals(path) ? null : path;
		Long teamId = login.getPrincipal() instanceof TeamMember member ? member.getTeamId() : null;
		auditLog.record(teamId, login.getName(), action.substring(0, Math.min(action.length(), MAX_ACTION)),
				note != null ? note.toString() : target, status, request.getRemoteAddr());
	}

}
