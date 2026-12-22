package com.querysentinel.sandbox;

import com.querysentinel.common.SqlDatabase;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 쿼리 결과의 행 수와 순서에 무관한 해시 합. 두 결과가 같은 행 집합인지 비교하는 데 쓴다.
 * 행 순서까지 같은지는 확인하지 않는다.
 */
record ResultFingerprint(long rows, long hashSum) {

	static ResultFingerprint of(SqlDatabase database, String schema, String sql, int timeoutSeconds)
			throws SQLException {
		try (Connection connection = database.open(); Statement statement = connection.createStatement()) {
			connection.setCatalog(schema);
			statement.setQueryTimeout(timeoutSeconds);
			statement.setFetchSize(Integer.MIN_VALUE);
			try (ResultSet rs = statement.executeQuery(sql)) {
				int columns = rs.getMetaData().getColumnCount();
				MessageDigest digest = sha256();
				long rows = 0;
				long sum = 0;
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
					sum += ByteBuffer.wrap(digest.digest()).getLong();
				}
				return new ResultFingerprint(rows, sum);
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
