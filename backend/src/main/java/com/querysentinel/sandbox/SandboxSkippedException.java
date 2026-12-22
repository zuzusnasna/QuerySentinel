package com.querysentinel.sandbox;

/** 검증 조건을 갖추지 못해 실행하지 않은 경우. */
public class SandboxSkippedException extends RuntimeException {

	SandboxSkippedException(String message) {
		super(message);
	}

}
