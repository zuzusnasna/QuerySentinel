package com.querysentinel.sandbox;

import com.querysentinel.common.Engine;
import com.querysentinel.common.SqlDatabase;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 쿼리 결과의 행 수와 해시. hashSum은 행 순서에 무관하고 orderHash는 순서까지 본다.
 */
record ResultFingerprint(long rows, long hashSum, long orderHash) {

	boolean hasSameRows(ResultFingerprint other) {
		return rows == other.rows && hashSum == other.hashSum;
	}

	static ResultFingerprint of(SqlDatabase database, String schema, String sql, int timeoutSeconds)
			throws SQLException {
		try (Connection connection = database.open(schema)) {
			connection.setReadOnly(true);
			return of(connection, sql, timeoutSeconds);
		}
	}

	static ResultFingerprint of(Connection connection, String sql, int timeoutSeconds) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			SqlDatabase.stream(statement);
			try (ResultSet rs = statement.executeQuery(Engine.of(connection).write(sql))) {
				int columns = rs.getMetaData().getColumnCount();
				MessageDigest digest = sha256();
				long rows = 0;
				long sum = 0;
				long order = 0;
				while (rs.next()) {
					rows++;
					for (int i = 1; i <= columns; i++) {
						byte[] value = rs.getBytes(i);
						// 길이를 앞에 붙여 ("a","bc")와 ("ab","c")를 구분하고, NULL은 -1로 구분한다
						digest.update(ByteBuffer.allocate(4).putInt(value == null ? -1 : value.length).array());
						if (value != null) {
							digest.update(value);
						}
					}
					long hash = ByteBuffer.wrap(digest.digest()).getLong();
					sum += hash;
					order = order * 31 + hash;
				}
				return new ResultFingerprint(rows, sum, order);
			}
		}
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
