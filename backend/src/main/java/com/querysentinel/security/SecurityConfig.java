package com.querysentinel.security;

import com.querysentinel.account.AccountFilter;
import com.querysentinel.account.AccountService;
import com.querysentinel.account.ApiTokenFilter;
import com.querysentinel.account.ApiTokens;
import com.querysentinel.account.LoginLimiter;
import com.querysentinel.account.SsoLogin;
import com.querysentinel.audit.AuditFilter;
import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.Problems;
import com.querysentinel.team.TeamMember;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;

/** 화면 파일은 누구나 받을 수 있고, 데이터(/api)는 로그인해야 한다. 상태를 바꾸는 요청은 EDITOR부터 할 수 있다. */
@Configuration
class SecurityConfig {

	private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

	private static final String LOGIN = "POST /api/login";

	private static final String SSO_LOGIN = "GET /api/sso/callback";

	private static final int SIGNED_IN_SECONDS = 12 * 60 * 60;

	private static final Set<String> SSO_REASONS = Set.of(SsoLogin.PENDING, SsoLogin.DISABLED);

	/** API 토큰은 점검 실행 하나만 할 수 있다. 쿠키를 쓰지 않으므로 CSRF 토큰도, 세션도 없다. */
	@Bean
	@Order(1)
	SecurityFilterChain tokenChain(HttpSecurity http, ApiTokens tokens, LoginLimiter limiter, AuditLog audit)
			throws Exception {
		return http.securityMatcher(ApiTokenFilter::carriesToken)
			.authorizeHttpRequests(requests -> requests.requestMatchers(HttpMethod.POST, "/api/checks/run")
				.hasRole("CI")
				.anyRequest()
				.denyAll())
			.csrf(csrf -> csrf.disable())
			.logout(logout -> logout.disable())
			.requestCache(cache -> cache.disable())
			.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.exceptionHandling(errors -> errors.accessDeniedHandler((request, response, denied) -> Problems.write(response,
					HttpStatus.FORBIDDEN, "API 토큰으로는 점검 실행만 할 수 있습니다.")))
			.addFilterBefore(new ApiTokenFilter(tokens, limiter, audit), UsernamePasswordAuthenticationFilter.class)
			.addFilterBefore(new AuditFilter(audit), ExceptionTranslationFilter.class)
			.build();
	}

	/** Prometheus는 로그인할 수 없어 전용 토큰으로 받는다. QS_METRICS_TOKEN이 비어 있으면 누구에게도 주지 않는다. */
	@Bean
	@Order(0)
	SecurityFilterChain scrapeChain(HttpSecurity http, @Value("${querysentinel.metrics.token:}") String token) throws Exception {
		if (!token.isEmpty() && token.length() < 32) {
			throw new IllegalStateException("QS_METRICS_TOKEN은 32자 이상이어야 합니다.");
		}
		byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
		return http.securityMatcher("/actuator/prometheus")
			.authorizeHttpRequests(requests -> requests.anyRequest().access((authentication, context) -> {
				String sent = context.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
				return new AuthorizationDecision(!token.isEmpty() && sent != null
						&& MessageDigest.isEqual(expected, sent.getBytes(StandardCharsets.UTF_8)));
			}))
			.csrf(csrf -> csrf.disable())
			.logout(logout -> logout.disable())
			.requestCache(cache -> cache.disable())
			.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
			.build();
	}

	@Bean
	SecurityFilterChain filterChain(HttpSecurity http, LoginLimiter limiter, AccountService accounts, AuditLog audit,
			SsoLogin ssoLogin)
			throws Exception {
		return http
			.authorizeHttpRequests(requests -> requests.requestMatchers("/api/session", "/api/login", "/api/logout", "/api/sso/**", "/api/sso")
				.permitAll()
				.requestMatchers("/api/account/**")
				.authenticated()
				.requestMatchers("/api/users/**", "/api/audit/**", "/api/dataset/**", "/api/tokens/**")
				.hasAnyRole("ADMIN", "OPERATOR")
				.requestMatchers("/api/teams/**")
				.hasRole("OPERATOR")
				.requestMatchers(HttpMethod.PUT, "/api/llm")
				.hasRole("OPERATOR")
				.requestMatchers(HttpMethod.GET, "/api/**")
				.authenticated()
				.requestMatchers("/api/**")
				.hasAnyRole("EDITOR", "ADMIN", "OPERATOR")
				.requestMatchers("/actuator/health")
				.permitAll()
				// 지표는 모든 팀의 합계라 운영자만 본다
				.requestMatchers("/actuator/metrics", "/actuator/metrics/**")
				.hasRole("OPERATOR")
				.requestMatchers("/actuator/**")
				.denyAll()
				.anyRequest()
				.permitAll())
			.csrf(csrf -> csrf.spa())
			// 거절한 요청을 기억해 두지 않는다. 기억하면 로그인하지 않은 요청마다 DB에 세션이 생긴다
			.requestCache(cache -> cache.disable())
			.headers(headers -> headers.contentSecurityPolicy(policy -> policy.policyDirectives(
					"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:; "
							+ "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")))
			.formLogin(login -> login.loginProcessingUrl("/api/login")
				.successHandler((request, response, user) -> {
					limiter.succeeded(user.getName(), request.getRemoteAddr());
					request.getSession().setMaxInactiveInterval(SIGNED_IN_SECONDS);
					accounts.loggedIn(user.getName());
					audit.record(team(user), user.getName(), LOGIN, null, HttpStatus.NO_CONTENT.value(), request.getRemoteAddr());
					response.setStatus(HttpServletResponse.SC_NO_CONTENT);
				})
				.failureHandler((request, response, error) -> {
					String username = request.getParameter("username") == null ? "" : request.getParameter("username");
					limiter.failed(username, request.getRemoteAddr());
					// 아이디 칸에 비밀번호를 잘못 넣는 일이 있어, 있는 계정일 때만 이름을 남긴다
					audit.record(accounts.teamOf(username).orElse(null), accounts.exists(username) ? username.strip().toLowerCase() : "(없는 계정)", LOGIN, null,
							HttpStatus.UNAUTHORIZED.value(), request.getRemoteAddr());
					Problems.write(response, HttpStatus.UNAUTHORIZED, "아이디나 비밀번호가 맞지 않습니다.");
				}))
			.oauth2Login(login -> login.loginPage("/")
				.authorizationEndpoint(endpoint -> endpoint.baseUri("/api/sso/start"))
				.redirectionEndpoint(endpoint -> endpoint.baseUri("/api/sso/callback"))
				.userInfoEndpoint(endpoint -> endpoint.oidcUserService(ssoLogin))
				.successHandler((request, response, user) -> {
					request.getSession().setMaxInactiveInterval(SIGNED_IN_SECONDS);
					accounts.loggedIn(user.getName());
					audit.record(team(user), user.getName(), SSO_LOGIN, null, HttpStatus.NO_CONTENT.value(), request.getRemoteAddr());
					response.sendRedirect("/");
				})
				.failureHandler((request, response, error) -> {
					String code = error instanceof OAuth2AuthenticationException sso ? sso.getError().getErrorCode() : "";
					String reason = SSO_REASONS.contains(code) ? code : "failed";
					if (reason.equals("failed")) {
						log.warn("SSO 로그인 실패: {}", error.getMessage());
					}
					audit.record(null, "(SSO)", SSO_LOGIN, reason, HttpStatus.UNAUTHORIZED.value(), request.getRemoteAddr());
					response.sendRedirect("/?sso=" + reason);
				}))
			.logout(logout -> logout.logoutUrl("/api/logout")
				.logoutSuccessHandler((request, response, user) -> {
					if (user != null) {
						audit.record(team(user), user.getName(), "POST /api/logout", null, HttpStatus.NO_CONTENT.value(),
								request.getRemoteAddr());
					}
					response.setStatus(HttpServletResponse.SC_NO_CONTENT);
				}))
			.exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
				.accessDeniedHandler((request, response, denied) -> Problems.write(response, HttpStatus.FORBIDDEN,
						denied instanceof CsrfException ? "화면이 오래됐습니다. 새로고침한 뒤 다시 시도하세요." : "이 작업을 할 권한이 없습니다.")))
			.addFilterBefore(new LoginLimitFilter(limiter), UsernamePasswordAuthenticationFilter.class)
			.addFilterBefore(new AccountFilter(accounts), ExceptionTranslationFilter.class)
			.addFilterBefore(new AuditFilter(audit), ExceptionTranslationFilter.class)
			.build();
	}

	private static Long team(Authentication login) {
		return login.getPrincipal() instanceof TeamMember member ? member.getTeamId() : null;
	}

	@Bean
	static PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

}
