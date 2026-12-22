package com.querysentinel.account;

import com.querysentinel.common.QsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

/** 서명과 발급자, 대상을 확인한 ID 토큰으로 이 도구의 계정을 찾는다. */
@Component
public class SsoLogin implements OAuth2UserService<OidcUserRequest, OidcUser> {

	/** 화면이 이유를 보여줄 수 있는 실패 */
	public static final String PENDING = "pending";

	public static final String DISABLED = "disabled";

	private static final Logger log = LoggerFactory.getLogger(SsoLogin.class);

	private final AccountService accounts;

	private final Role defaultRole;

	SsoLogin(AccountService accounts, QsProperties properties) {
		this.accounts = accounts;
		String role = properties.sso().defaultRole();
		this.defaultRole = role == null || role.isBlank() ? null : Role.valueOf(role.strip());
		if (defaultRole == Role.ADMIN || defaultRole == Role.OPERATOR) {
			throw new IllegalStateException("QS_SSO_DEFAULT_ROLE에는 VIEWER나 EDITOR만 쓸 수 있습니다.");
		}
	}

	@Override
	public OidcUser loadUser(OidcUserRequest request) {
		OidcIdToken token = request.getIdToken();
		String name = token.getPreferredUsername() != null ? token.getPreferredUsername() : token.getEmail();
		Account account = accounts.ssoAccount(token.getIssuer().toString(), token.getSubject(), name, defaultRole);
		if (!account.isActive()) {
			log.info("SSO 로그인 거부: {} ({})", account.getUsername(), account.isPending() ? "승인 대기" : "중지");
			throw new OAuth2AuthenticationException(new OAuth2Error(account.isPending() ? PENDING : DISABLED));
		}
		return new SsoUser(account);
	}

}
