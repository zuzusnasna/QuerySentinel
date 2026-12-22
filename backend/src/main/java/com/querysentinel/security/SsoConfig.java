package com.querysentinel.security;

import com.querysentinel.common.QsProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.util.function.SingletonSupplier;

@Configuration
class SsoConfig {

	static final String ID = "sso";

	/** 발급자 정보는 처음 로그인할 때 읽는다. SSO 서버가 꺼져 있어도 이 도구는 뜨고 비밀번호로 들어올 수 있어야 한다. */
	@Bean
	ClientRegistrationRepository ssoRegistration(QsProperties properties) {
		QsProperties.Sso sso = properties.sso();
		SingletonSupplier<ClientRegistration> registration = SingletonSupplier
			.of(() -> ClientRegistrations.fromIssuerLocation(sso.issuer().strip())
				.registrationId(ID)
				.clientId(sso.clientId())
				.clientSecret(sso.clientSecret())
				.redirectUri(properties.schedule().baseUrl().replaceAll("/+$", "") + "/api/sso/callback")
				.scope("openid", "profile", "email")
				.build());
		return id -> sso.isEnabled() && ID.equals(id) ? registration.obtain() : null;
	}

	/** 로그인에만 쓰고 SSO 서버의 다른 API는 부르지 않으므로 액세스 토큰을 보관하지 않는다. */
	@Bean
	OAuth2AuthorizedClientRepository noTokens() {
		return new OAuth2AuthorizedClientRepository() {

			@Override
			public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String id, Authentication user,
					HttpServletRequest request) {
				return null;
			}

			@Override
			public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication user,
					HttpServletRequest request, HttpServletResponse response) {
			}

			@Override
			public void removeAuthorizedClient(String id, Authentication user, HttpServletRequest request,
					HttpServletResponse response) {
			}

		};
	}

}
