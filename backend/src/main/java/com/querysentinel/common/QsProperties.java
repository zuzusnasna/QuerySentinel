package com.querysentinel.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("querysentinel")
public record QsProperties(Target target, Sandbox sandbox, Measure measure, Judge judge) {

	public record Target(String url, String username, String password, String schema) {
	}

	public record Sandbox(String url, String username, String password, long maxCloneRows) {
	}

	public record Measure(int samples, int timeoutSeconds) {
	}

	public record Judge(double warnRatio, double failRatio, double minBaselineMs, long minRows) {
	}

}
