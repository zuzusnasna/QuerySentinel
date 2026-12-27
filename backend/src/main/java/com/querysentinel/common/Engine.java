package com.querysentinel.common;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 감시하는 DB의 종류. 도구 안에서는 쿼리와 DDL을 MySQL 표기(이름은 {@code `}, 문자열은 {@code '})로 다루고,
 * 받을 때와 DB에 보내거나 화면에 보일 때만 여기서 바꾼다.
 */
public enum Engine {

	MYSQL, POSTGRES, MARIADB, SQLSERVER, ORACLE;

	/** 인덱스 수정안과 검증까지만 지원하는지 */
	public boolean isIndexOnly() {
		return this == SQLSERVER || this == ORACLE;
	}

	public String label() {
		return switch (this) {
			case MYSQL -> "MySQL";
			case POSTGRES -> "PostgreSQL";
			case MARIADB -> "MariaDB";
			case SQLSERVER -> "SQL Server";
			case ORACLE -> "Oracle";
		};
	}

	/** MySQL 문법을 그대로 쓰는지 */
	public boolean isMysql() {
		return this == MYSQL || this == MARIADB;
	}

	/** MariaDB는 인덱스를 INVISIBLE이 아니라 IGNORED로 숨긴다. */
	private static final Pattern IGNORED = Pattern.compile("(\\bALTER\\s+INDEX\\s+(?:`[^`]*`|\\w+)\\s+)(INVISIBLE|VISIBLE)\\b",
			Pattern.CASE_INSENSITIVE);

	public static Engine ofUrl(String jdbcUrl) {
		return jdbcUrl.startsWith("jdbc:postgresql:") ? POSTGRES : jdbcUrl.startsWith("jdbc:sqlserver:") ? SQLSERVER
				: jdbcUrl.startsWith("jdbc:oracle:") ? ORACLE : MYSQL;
	}

	/** MariaDB는 MySQL 드라이버와 jdbc:mysql 주소로 접속해, 서버 버전 문자열로만 가릴 수 있다. */
	public static Engine of(Connection connection) throws SQLException {
		Engine byUrl = ofUrl(connection.getMetaData().getURL());
		return byUrl == MYSQL && connection.getMetaData().getDatabaseProductVersion().contains("MariaDB") ? MARIADB : byUrl;
	}

	/** 사람이 이 DB의 문법으로 쓴 SQL을 도구 안의 표기로 바꾼다. 안전하게 읽을 수 없으면 InvalidSqlException */
	public String read(String sql) {
		return switch (this) {
			case POSTGRES -> PostgresSyntax.read(sql);
			case SQLSERVER -> SqlServerSyntax.read(sql);
			case ORACLE -> OracleSyntax.read(sql);
			case MYSQL, MARIADB -> sql;
		};
	}

	/** 도구 안의 표기로 된 쿼리를 이 DB에서 실행할 수 있는 문장으로 바꾼다. null은 그대로 둔다. */
	public String write(String sql) {
		if (sql == null || isMysql()) {
			return sql;
		}
		return this == POSTGRES ? PostgresSyntax.write(sql) : this == ORACLE ? OracleSyntax.write(sql) : SqlServerSyntax.write(sql);
	}

	/** DDL 하나를 이 DB에서 실행할 문장들로 바꾼다. */
	public List<String> ddl(String ddl) {
		return DdlSyntax.statements(ddl).stream().flatMap(each -> statement(each).stream()).toList();
	}

	private List<String> statement(String ddl) {
		if (this == POSTGRES) {
			return PostgresSyntax.ddl(ddl);
		}
		if (this == SQLSERVER) {
			return SqlServerSyntax.ddl(ddl);
		}
		if (this == ORACLE) {
			return OracleSyntax.ddl(ddl);
		}
		return List.of(this == MARIADB ? IGNORED.matcher(ddl).replaceAll(found -> found.group(1)
				+ (found.group(2).equalsIgnoreCase("VISIBLE") ? "NOT IGNORED" : "IGNORED")) : ddl);
	}

	/** 화면에 보일 DDL. null은 그대로 둔다. */
	public String showDdl(String ddl) {
		return ddl == null ? null : String.join(";\n", ddl(ddl));
	}

}
