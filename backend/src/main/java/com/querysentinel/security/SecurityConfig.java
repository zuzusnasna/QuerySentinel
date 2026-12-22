package com.querysentinel.security;

import com.querysentinel.common.QsProperties;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;

/** 팀이 함께 쓰는 계정 하나로 로그인한다. 화면 파일은 누구나 받을 수 있고, 데이터(/api)는 로그인해야 한다. */
@Configuration
class SecurityConfig {

	static final String USERNAME = "admin";

	private static final int MIN_PASSWORD_LENGTH = 12;

	/** BCrypt가 받는 최대 길이 */
	private static final int MAX_PASSWORD_BYTES = 72;

	@Bean
	SecurityFilterChain filterChain(HttpSecurity http, LoginLimiter limiter) throws Exception {
		return http
			.authorizeHttpRequests(requests -> requests.requestMatchers("/api/session", "/api/login", "/api/logout")
				.permitAll()
				.requestMatchers("/api/**")
				.authenticated()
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
					limiter.succeeded();
					response.setStatus(HttpServletResponse.SC_NO_CONTENT);
				})
				.failureHandler((request, response, error) -> {
					limiter.failed();
					LoginLimiter.writeProblem(response, HttpStatus.UNAUTHORIZED, "비밀번호가 맞지 않습니다.");
				}))
			.logout(logout -> logout.logoutUrl("/api/logout")
				.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
			.exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
			.addFilterBefore(limiter, UsernamePasswordAuthenticationFilter.class)
			.build();
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	UserDetailsService users(QsProperties properties, PasswordEncoder encoder) {
		String password = properties.password();
		if (password == null || password.length() < MIN_PASSWORD_LENGTH
				|| password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
			throw new IllegalStateException(
					"QS_PASSWORD는 " + MIN_PASSWORD_LENGTH + "자 이상, " + MAX_PASSWORD_BYTES + "바이트 이하여야 합니다.");
		}
		return new InMemoryUserDetailsManager(
				User.withUsername(USERNAME).password(encoder.encode(password)).roles("USER").build());
	}

}
