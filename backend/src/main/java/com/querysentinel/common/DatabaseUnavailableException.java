package com.querysentinel.common;

public class DatabaseUnavailableException extends RuntimeException {

	public DatabaseUnavailableException(String name, Throwable cause) {
		super(name + " DB에 연결할 수 없습니다.", cause);
	}

}
