package com.querysentinel.account;

import com.querysentinel.team.TeamMember;
import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

/** 로그인한 순간의 계정. 세션에 남으므로, 요청마다 sessionVersion을 지금 계정과 비교한다. */
public class LoginUser extends User implements TeamMember {

	/** 세션이 DB에 저장되므로, 배포한 뒤에도 읽을 수 있게 고정한다 */
	private static final long serialVersionUID = 1L;

	private final int sessionVersion;

	private final long teamId;

	LoginUser(Account account) {
		super(account.getUsername(), account.isSso() ? "" : account.getPasswordHash(), account.isActive(), true, true, true,
				List.of(new SimpleGrantedAuthority("ROLE_" + account.getRole())));
		this.sessionVersion = account.getSessionVersion();
		this.teamId = account.getTeamId();
	}

	/** 이 사람이 볼 수 있는 유일한 팀. {@link com.querysentinel.team.TeamId}가 읽는다. */
	@Override
	public long getTeamId() {
		return teamId;
	}

	public boolean isOperator() {
		return getAuthorities().contains(new SimpleGrantedAuthority("ROLE_" + Role.OPERATOR));
	}

	int sessionVersion() {
		return sessionVersion;
	}

}
