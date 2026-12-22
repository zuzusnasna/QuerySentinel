package com.querysentinel.team;

import com.querysentinel.common.SqlDatabase;

/**
 * 한 팀이 감시하는 DB.
 * @param target 읽기 전용 접속. @param schema 감시할 스키마. @param sandbox 같은 인스턴스의 sandbox_* 임시 스키마에만 쓰는 접속
 */
public record TeamDatabase(SqlDatabase target, String schema, SqlDatabase sandbox) implements AutoCloseable {

	@Override
	public void close() {
		target.close();
		sandbox.close();
	}

}
