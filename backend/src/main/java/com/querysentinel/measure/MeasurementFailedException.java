package com.querysentinel.measure;

/** 연결은 됐지만 쿼리를 실행하지 못한 경우(시간 초과, 없는 테이블 등). */
public class MeasurementFailedException extends RuntimeException {

	public MeasurementFailedException(String message, Throwable cause) {
		super(message, cause);
	}

}
