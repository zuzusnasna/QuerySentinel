package com.querysentinel.account;

import com.querysentinel.team.TeamMember;
import java.security.Principal;

/** API 토큰으로 온 요청. 작업 기록에는 "token#번호 이름"으로 남는다. 아이디에는 #을 쓸 수 없어 사람과 섞이지 않는다. */
public class TokenUser implements Principal, TeamMember {

	private final String name;

	private final long teamId;

	TokenUser(long id, String name, long teamId) {
		this.name = "token#" + id + " " + name;
		this.teamId = teamId;
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public long getTeamId() {
		return teamId;
	}

}
