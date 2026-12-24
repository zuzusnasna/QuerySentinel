package com.querysentinel.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("querysentinel")
public record QsProperties(String password, Target target, Sandbox sandbox, Measure measure, Judge judge, Growth growth,
		Schedule schedule, Sso sso, Llm llm) {

	/** 규칙이 고치지 못한 쿼리를 물어볼 Ollama. enabled는 화면에서 켜거나 끄기 전의 값이다. */
	public record Llm(boolean enabled, String url, String model, int timeoutSeconds) {
	}

	/**
	 * OpenID Connect 로그인. issuer가 비어 있으면 쓰지 않는다.
	 * @param defaultRole 처음 들어온 사람의 권한(VIEWER, EDITOR). 비어 있으면 관리자가 승인해야 쓸 수 있다
	 */
	public record Sso(String issuer, String clientId, String clientSecret, String name, String defaultRole) {

		public boolean isEnabled() {
			return issuer != null && !issuer.isBlank();
		}

	}

	public record Target(String url, String username, String password, String schema) {
	}

	public record Sandbox(String url, String username, String password, long maxCloneRows) {
	}

	/** @param parallelServers 앱 한 대가 동시에 측정하는 DB 서버 수. 같은 DB 서버에서는 늘 하나씩 잰다 */
	public record Measure(int samples, int timeoutSeconds, int parallelServers) {
	}

	/** @param alertWebhookUrl 비어 있으면 알리지 않는다. 보관 일수는 0이면 지우지 않는다 */
	public record Schedule(String checkCron, String alertWebhookUrl, String baseUrl, int retentionDays,
			int auditRetentionDays) {
	}

	/** 데이터 증가 예측: 늘린 뒤의 테이블 상한과, 예상 시간이 이만큼이면 경고/실패로 보는 기준 */
	public record Growth(long maxRows, double warnMs, double failMs) {
	}

	public record Judge(double warnRatio, double failRatio, double minBaselineMs, long minRows) {
	}

}
