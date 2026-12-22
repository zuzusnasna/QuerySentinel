package com.querysentinel.account;

/**
 * VIEWER는 보기만, EDITOR는 등록·점검·검증까지, ADMIN은 자기 팀의 계정 관리와 작업 기록까지 할 수 있다. OPERATOR는 팀을
 * 만들고 DB를 연결하며 모든 팀의 계정을 관리한다.
 */
public enum Role {

	VIEWER, EDITOR, ADMIN, OPERATOR

}
