package com.querysentinel.team;

/** 한 팀에 속해 요청하는 주체. 로그인한 사람이거나 API 토큰이다. {@link TeamId}와 작업 기록이 읽는다. */
public interface TeamMember {

	long getTeamId();

}
