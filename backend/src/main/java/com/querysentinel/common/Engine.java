package com.querysentinel.common;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;

/**
 * 감시하는 DB의 종류. 도구 안에서는 쿼리와 DDL을 MySQL 표기(이름은 {@code `}, 문자열은 {@code '})로 다루고,
 * 받을 때와 DB에 보내거나 화면에 보일 때만 여기서 바꾼다.
 */
public enum Engine {

	MYSQL, POSTGRES;

	public static Engine ofUrl(String jdbcUrl) {
		return jdbcUrl.startsWith("jdbc:postgresql:") ? POSTGRES : MYSQL;
	}

	public static Engine of(Connection connection) throws SQLException {
		return ofUrl(connection.getMetaData().getURL());
	}

	/** 사람이 이 DB의 문법으로 쓴 SQL을 도구 안의 표기로 바꾼다. 안전하게 읽을 수 없으면 InvalidSqlException */
	public String read(String sql) {
		return this == POSTGRES ? PostgresSyntax.read(sql) : sql;
	}

	/** 도구 안의 표기로 된 쿼리를 이 DB에서 실행할 수 있는 문장으로 바꾼다. null은 그대로 둔다. */
	public String write(String sql) {
		return this == POSTGRES && sql != null ? PostgresSyntax.write(sql) : sql;
	}

	/** DDL 하나를 이 DB에서 실행할 문장들로 바꾼다. */
	public List<String> ddl(String ddl) {
		return DdlSyntax.statements(ddl).stream().flatMap(each -> this == POSTGRES ? PostgresSyntax.ddl(each).stream() : Stream.of(each)).toList();
	}

	/** 화면에 보일 DDL. null은 그대로 둔다. */
	public String showDdl(String ddl) {
		return ddl == null ? null : String.join(";\n", ddl(ddl));
	}

}
