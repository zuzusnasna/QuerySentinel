package com.querysentinel.team;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 팀이 감시할 MySQL. 대상과 샌드박스는 같은 인스턴스여야 하므로 주소는 하나다. JDBC 주소를 그대로 받으면 위험한 접속
 * 옵션을 넣을 수 있어 호스트와 포트만 받는다.
 */
record ConnectionSettings(
		@NotNull @Size(max = 255) @Pattern(regexp = "[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?",
				message = "호스트 이름이나 IPv4 주소만 쓸 수 있습니다") String host,
		@NotNull @Min(1) @Max(65535) Integer port,
		@NotNull @Pattern(regexp = "(?i)(?!(mysql|sys|information_schema|performance_schema|sandbox_.*)$)[a-z0-9_$-]{1,64}",
				message = "감시할 스키마 이름을 쓰세요. 시스템 스키마와 sandbox_로 시작하는 이름은 쓸 수 없습니다") String schema,
		@NotBlank @Size(max = 32) String targetUsername, @NotBlank @Size(max = 200) String targetPassword,
		@NotBlank @Size(max = 32) String sandboxUsername, @NotBlank @Size(max = 200) String sandboxPassword) {

	String url() {
		return "jdbc:mysql://" + host + ":" + port
				+ "/?serverTimezone=Asia/Seoul&characterEncoding=UTF-8&connectTimeout=5000&allowLoadLocalInfile=false";
	}

	/** 비밀번호가 로그에 남지 않게 한다. */
	@Override
	public String toString() {
		return host + ":" + port + "/" + schema;
	}

}
