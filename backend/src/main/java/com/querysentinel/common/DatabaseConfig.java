package com.querysentinel.common;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(QsProperties.class)
class DatabaseConfig {

	@Bean
	SqlDatabase targetDatabase(QsProperties properties) {
		var target = properties.target();
		return new SqlDatabase("target", target.url(), target.username(), target.password());
	}

	@Bean
	SqlDatabase sandboxDatabase(QsProperties properties) {
		var sandbox = properties.sandbox();
		return new SqlDatabase("sandbox", sandbox.url(), sandbox.username(), sandbox.password());
	}

}
