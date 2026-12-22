package com.querysentinel.common;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** 컨트롤러에 닿기 전에 막은 요청에도 화면이 읽는 형식으로 답한다. */
public final class Problems {

	private Problems() {
	}

	/** @param detail 코드에 적힌 문구만 넣는다. JSON으로 이스케이프하지 않는다 */
	public static void write(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write("{\"status\":" + status.value() + ",\"detail\":\"" + detail + "\"}");
	}

}
