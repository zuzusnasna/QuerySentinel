package com.querysentinel.account;

import java.util.Map;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/** SSO로 로그인한 계정. 확인이 끝난 토큰과 개인 정보는 세션에 남기지 않는다. */
public class SsoUser extends LoginUser implements OidcUser {

	private static final long serialVersionUID = 1L;

	SsoUser(Account account) {
		super(account);
	}

	@Override
	public String getName() {
		return getUsername();
	}

	@Override
	public Map<String, Object> getAttributes() {
		return Map.of();
	}

	@Override
	public Map<String, Object> getClaims() {
		return Map.of();
	}

	@Override
	public OidcUserInfo getUserInfo() {
		return null;
	}

	@Override
	public OidcIdToken getIdToken() {
		return null;
	}

}
