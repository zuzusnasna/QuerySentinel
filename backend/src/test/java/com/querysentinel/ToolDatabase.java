package com.querysentinel;

import org.flywaydb.core.Flyway;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 앱을 띄우지 않고 도구 DB만 쓰는 테스트용 접속. */
public final class ToolDatabase {

	private ToolDatabase() {
	}

	public static DataSourceProperties properties() {
		return MySqlContainers.tool();
	}

	public static JdbcClient jdbc() {
		DataSourceProperties tool = properties();
		DriverManagerDataSource source = new DriverManagerDataSource(tool.getUrl(), tool.getUsername(), tool.getPassword());
		Flyway.configure().dataSource(source).load().migrate();
		return JdbcClient.create(source);
	}

}
