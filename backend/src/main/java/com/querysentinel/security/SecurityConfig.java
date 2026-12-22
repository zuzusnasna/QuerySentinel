package com.querysentinel.security;

import com.querysentinel.account.AccountFilter;
import com.querysentinel.account.AccountService;
import com.querysentinel.account.LoginLimiter;
import com.querysentinel.audit.AuditFilter;
import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.Problems;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;

/** 화면 파일은 누구나 받을 수 있고, 데이터(/api)는 로그인해야 한다. 상태를 바꾸는 요청은 EDITOR부터 할 수 있다. */
@Configuration
class SecurityConfig {

	private static final String LOGIN = "POST /api/login";

	@Bean
	SecurityFilterChain filterChain(HttpSecurity http, LoginLimiter limiter, AccountService accounts, AuditLog audit)
			throws Exception {
		return http
			.authorizeHttpRequests(requests -> requests.requestMatchers("/api/session", "/api/login", "/api/logout")
				.permitAll()
				.requestMatchers("/api/account/**")
				.authenticated()
				.requestMatchers("/api/users/**", "/api/audit/**", "/api/dataset/**")
				.hasRole("ADMIN")
				.requestMatchers(HttpMethod.GET, "/api/**")
				.authenticated()
				.requestMatchers("/api/**")
				.hasAnyRole("EDITOR", "ADMIN")
				.requestMatchers("/actuator/health")
				.permitAll()
				.requestMatchers("/actuator/**")
				.denyAll()
				.anyRequest()
				.permitAll())
			.csrf(csrf -> csrf.spa())
			.headers(headers -> headers.contentSecurityPolicy(policy -> policy.policyDirectives(
					"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:; "
							+ "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")))
			.formLogin(login -> login.loginProcessingUrl("/api/login")
				.successHandler((request, response, user) -> {
					limiter.succeeded(user.getName());
					accounts.loggedIn(user.getName());
					audit.record(user.getName(), LOGIN, null, HttpStatus.NO_CONTENT.value(), request.getRemoteAddr());
					response.setStatus(HttpServletResponse.SC_NO_CONTENT);
				})
				.failureHandler((request, response, error) -> {
					String username = request.getParameter("username") == null ? "" : request.getParameter("username");
					limiter.failed(username);
					// 아이디 칸에 비밀번호를 잘못 넣는 일이 있어, 있는 계정일 때만 이름을 남긴다
					audit.record(accounts.exists(username) ? username.strip().toLowerCase() : "(없는 계정)", LOGIN, null,
							HttpStatus.UNAUTHORIZED.value(), request.getRemoteAddr());
					Problems.write(response, HttpStatus.UNAUTHORIZED, "아이디나 비밀번호가 맞지 않습니다.");
				}))
			.logout(logout -> logout.logoutUrl("/api/logout")
				.logoutSuccessHandler((request, response, user) -> {
					if (user != null) {
						audit.record(user.getName(), "POST /api/logout", null, HttpStatus.NO_CONTENT.value(),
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

	@Bean
	static PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

}
