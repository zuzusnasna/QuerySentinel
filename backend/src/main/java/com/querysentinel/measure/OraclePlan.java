package com.querysentinel.measure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 바로 앞에 실행한 문장의 실제 실행 계획. 규칙과 화면이 함께 쓰도록 MySQL의 실행 계획과 같은 이름으로 바꾼다. */
record OraclePlan(long rowsExamined, List<PlanRow> rows, String tree) {

	static OraclePlan read(Connection connection, String schema, List<IndexInfo> indexes) throws SQLException {
		String sqlId;
		int child;
		try (Statement statement = connection.createStatement(); ResultSet rs = statement
			.executeQuery("SELECT prev_sql_id, prev_child_number FROM v$session WHERE sid = SYS_CONTEXT('USERENV', 'SID')")) {
			rs.next();
			sqlId = rs.getString(1);
			child = rs.getInt(2);
		}
		String owner = OracleSchema.owner(connection, schema);
		double examined = 0;
		List<PlanRow> rows = new ArrayList<>();
		StringBuilder tree = new StringBuilder();
		boolean sorts = false;
		boolean groups = false;
		boolean lookups = false;
		try (PreparedStatement statement = connection.prepareStatement("SELECT p.depth, p.operation, p.options, p.object_name, "
				+ "p.object_alias, p.cardinality, p.last_output_rows, p.last_starts, p.access_predicates, p.filter_predicates, "
				+ "(SELECT CASE WHEN MAX(c.index_name) IS NULL THEN 0 ELSE 1 END FROM all_constraints c WHERE c.owner = ? "
				+ "AND c.constraint_type = 'P' AND c.index_name = p.object_name), "
				+ "(SELECT NVL(MAX(t.num_rows), 0) FROM all_tables t WHERE t.owner = p.object_owner AND t.table_name = p.object_name) "
				+ "FROM v$sql_plan_statistics_all p WHERE p.sql_id = ? AND p.child_number = ? ORDER BY p.id")) {
			statement.setString(1, owner);
			statement.setString(2, sqlId);
			statement.setInt(3, child);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String operation = rs.getString(2);
					String options = rs.getString(3) == null ? "" : rs.getString(3);
					String object = rs.getString(4);
					long returned = rs.getLong(7);
					boolean scan = operation.equals("INDEX") || operation.equals("TABLE ACCESS") && options.contains("FULL");
					double read = !scan ? 0 : operation.equals("INDEX") ? returned : (double) rs.getLong(8) * rs.getLong(12);
					examined += read;
					tree.append("  ".repeat(rs.getInt(1)))
						.append((operation + " " + options).strip())
						.append(object == null ? "" : " " + object.toLowerCase(Locale.ROOT))
						.append(String.format(Locale.ROOT, " (실제 %,d행)", returned))
						.append('\n');
					sorts |= operation.equals("SORT") && options.startsWith("ORDER BY")
							|| operation.equals("WINDOW") && options.startsWith("SORT");
					groups |= (operation.equals("HASH") || operation.equals("SORT"))
							&& (options.startsWith("GROUP BY") || options.startsWith("UNIQUE")) && !options.contains("NOSORT");
					lookups |= operation.equals("TABLE ACCESS") && options.contains("ROWID");
					if (!scan) {
						continue;
					}
					String alias = rs.getString(5);
					String table = alias == null ? object : alias.split("@")[0].replace("\"", "");
					String key = !operation.equals("INDEX") ? null
							: rs.getInt(11) == 1 ? "PRIMARY" : object.toLowerCase(Locale.ROOT);
					rows.add(new PlanRow("SIMPLE", table.toLowerCase(Locale.ROOT), access(operation, options, rs.getString(9)), null, key,
							rs.getLong(6), read == 0 ? null : Math.round(Math.min(1, returned / read) * 10_000) / 100.0,
							rs.getString(10) == null ? null : "Using where"));
				}
			}
		}
		if (tree.isEmpty()) {
			throw new SQLException("실행 계획을 받지 못했습니다. 계정에 v_$session과 v_$sql_plan_statistics_all 조회 권한이 있는지 확인하세요.");
		}
		return new OraclePlan(Math.round(examined), annotate(rows, sorts, groups, lookups), tree.toString().stripTrailing());
	}

	private static String access(String operation, String options, String predicates) {
		if (operation.equals("TABLE ACCESS")) {
			return "ALL";
		}
		if (options.startsWith("UNIQUE")) {
			return "const";
		}
		if (!options.startsWith("RANGE")) {
			return "index";
		}
		return predicates != null && predicates.matches("(?s).*([<>]| LIKE ).*") ? "range" : "ref";
	}

	/** MySQL처럼 정렬과 묶기는 가장 먼저 읽는 테이블에 적는다. */
	private static List<PlanRow> annotate(List<PlanRow> rows, boolean sorts, boolean groups, boolean lookups) {
		if (!rows.isEmpty()) {
			PlanRow first = rows.getFirst();
			List<String> extra = new ArrayList<>();
			if (first.extra() != null) {
				extra.add(first.extra());
			}
			if (groups) {
				extra.add("Using temporary");
			}
			if (sorts) {
				extra.add("Using filesort");
			}
			if (!lookups && rows.size() == 1 && first.key() != null && !first.key().equals("PRIMARY")) {
				extra.add("Using index");
			}
			rows.set(0, new PlanRow(first.selectType(), first.table(), first.accessType(), null, first.key(), first.rows(),
					first.filtered(), extra.isEmpty() ? null : String.join("; ", extra)));
		}
		return List.copyOf(rows);
	}

}
