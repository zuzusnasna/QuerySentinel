package com.querysentinel.account;

import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

/** 로그인한 순간의 계정. 세션에 남으므로, 요청마다 sessionVersion을 지금 계정과 비교한다. */
public class LoginUser extends User {

	private final int sessionVersion;

	LoginUser(Account account) {
		super(account.getUsername(), account.getPasswordHash(), account.isActive(), true, true, true,
				List.of(new SimpleGrantedAuthority("ROLE_" + account.getRole())));
		this.sessionVersion = account.getSessionVersion();
	}

	int sessionVersion() {
		return sessionVersion;
	}

}
