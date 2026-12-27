package com.querysentinel.team;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 팀 화면에서 저장하는 계정이 읽기보다 많은 권한을 가졌는지 본다. 샌드박스 계정은 sandbox_* 안에서는 무엇이든 할 수 있다.
 * 역할(role)로 받은 권한은 켜지 않았어도 계정이 켤 수 있으므로 함께 본다.
 */
final class AccountPrivileges {

	private static final Set<String> MYSQL_READ_ONLY = Set.of("USAGE", "SELECT", "SHOW VIEW", "SHOW DATABASES", "PROCESS",
			"REPLICATION CLIENT",
			// MariaDB가 REPLICATION CLIENT를 보여 주는 이름
			"BINLOG MONITOR", "SLAVE MONITOR", "REPLICA MONITOR");

	private static final Pattern MYSQL_GRANT = Pattern.compile("^GRANT (.*?) ON (?:TABLE |FUNCTION |PROCEDURE )?(.*?) TO (?:[`'\"]|PUBLIC\\b)");

	private static final Pattern MYSQL_ROLES = Pattern.compile("^GRANT ([`\"].*[`\"]) TO ");

	private static final Pattern COLUMNS = Pattern.compile("\\s*\\((?:`[^`]*`|[^)`])*\\)");

	private static final String POSTGRES_ROLE = "SELECT r.rolname FROM pg_roles r WHERE pg_has_role(current_user, r.oid, 'MEMBER') "
			+ "AND (r.rolsuper OR r.rolcreaterole OR r.rolcreatedb OR r.rolreplication OR r.rolname IN "
			+ "('pg_write_all_data', 'pg_execute_server_program', 'pg_write_server_files', 'pg_read_server_files')) "
			+ "ORDER BY r.rolname = current_user DESC LIMIT 1";

	// CREATE ON SCHEMA는 보지 않는다. PostgreSQL 14까지는 public 스키마에 모든 계정이 만들 수 있다
	private static final String POSTGRES_WRITABLE = "SELECT n.nspname || '.' || t.relname FROM pg_roles r CROSS JOIN pg_class t "
			+ "JOIN pg_namespace n ON n.oid = t.relnamespace WHERE pg_has_role(current_user, r.oid, 'MEMBER') "
			+ "AND t.relkind IN ('r', 'p', 'v', 'm', 'f') AND n.nspname !~ '^(pg_|sandbox_)' AND n.nspname <> 'information_schema' "
			+ "AND has_schema_privilege(r.oid, n.oid, 'USAGE') AND (has_table_privilege(r.oid, t.oid, 'INSERT,UPDATE,DELETE,TRUNCATE') "
			+ "OR has_any_column_privilege(r.oid, t.oid, 'INSERT,UPDATE')) LIMIT 1";

	private static final String SQLSERVER_EXCESS = """
			SELECT '서버 권한 ' + permission_name COLLATE database_default FROM fn_my_permissions(NULL, 'SERVER')
			  WHERE permission_name NOT IN ('CONNECT SQL') AND permission_name NOT LIKE 'VIEW %'
			UNION ALL SELECT '데이터베이스 권한 ' + permission_name COLLATE database_default FROM fn_my_permissions(NULL, 'DATABASE')
			  WHERE permission_name NOT IN ('CONNECT', 'SELECT', 'SHOWPLAN') AND permission_name NOT LIKE 'VIEW %'
			UNION ALL SELECT s.name COLLATE database_default + '.' + t.name COLLATE database_default + ' 테이블에 쓰기' FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id
			  CROSS APPLY (SELECT QUOTENAME(s.name) + '.' + QUOTENAME(t.name) AS name) q
			  WHERE HAS_PERMS_BY_NAME(q.name, 'OBJECT', 'INSERT') = 1 OR HAS_PERMS_BY_NAME(q.name, 'OBJECT', 'UPDATE') = 1
			    OR HAS_PERMS_BY_NAME(q.name, 'OBJECT', 'DELETE') = 1 OR HAS_PERMS_BY_NAME(q.name, 'OBJECT', 'ALTER') = 1""";

	private AccountPrivileges() {
	}

	static void requireReadOnly(Connection connection, String account, boolean sandbox) throws SQLException {
		String excess = switch (Engine.of(connection)) {
			case POSTGRES -> postgres(connection);
			case SQLSERVER -> sqlServer(connection, sandbox);
			case ORACLE -> oracle(connection, sandbox);
			case MYSQL, MARIADB -> mysql(connection, sandbox);
		};
		if (excess != null) {
			throw ApiException.badRequest(account + " 계정의 권한이 과합니다: " + excess
					+ ". 읽기 전용 계정을 쓰세요. 쓰기는 샌드박스 계정의 sandbox_* 스키마에만 줄 수 있습니다.");
		}
	}

	private static String postgres(Connection connection) throws SQLException {
		List<String> role = column(connection, POSTGRES_ROLE);
		if (!role.isEmpty()) {
			return "관리 권한이 있는 역할 " + role.getFirst();
		}
		List<String> table = column(connection, POSTGRES_WRITABLE);
		return table.isEmpty() ? null : table.getFirst() + " 테이블에 쓰기";
	}

	/** 샌드박스 계정은 데이터베이스를 만들 수 있어야 하고, 자기가 만든 sandbox_* 안에서는 소유자다. 지금 데이터베이스에서는 읽기만 한다. */
	private static String sqlServer(Connection connection, boolean sandbox) throws SQLException {
		List<String> found = column(connection, sandbox ? SQLSERVER_EXCESS.replace("'CONNECT SQL'", "'CONNECT SQL', 'CREATE ANY DATABASE'")
				: SQLSERVER_EXCESS);
		return found.isEmpty() ? null : found.getFirst();
	}

	/** 대상 계정은 접속과 SELECT만 한다. 샌드박스 계정은 자기 스키마에 테이블을 만든다. 자기 테이블이 있는 계정은 대상으로 쓰지 않는다. */
	private static String oracle(Connection connection, boolean sandbox) throws SQLException {
		String allowed = sandbox ? "('CREATE SESSION', 'CREATE TABLE')" : "('CREATE SESSION')";
		String mine = "(SELECT USER FROM dual UNION ALL SELECT role FROM session_roles UNION ALL SELECT 'PUBLIC' FROM dual)";
		String users = "(SELECT username FROM all_users WHERE oracle_maintained = 'N')";
		String sql = "SELECT '시스템 권한 ' || privilege FROM session_privs WHERE privilege NOT IN " + allowed
				+ " UNION ALL SELECT table_schema || '.' || table_name || ' 테이블의 ' || privilege FROM all_tab_privs "
				+ "WHERE privilege IN ('INSERT', 'UPDATE', 'DELETE', 'ALTER', 'INDEX', 'REFERENCES', 'EXECUTE') AND grantee IN " + mine
				+ " AND table_schema IN " + users
				+ " UNION ALL SELECT table_schema || '.' || table_name || ' 컬럼의 ' || privilege FROM all_col_privs "
				+ "WHERE privilege IN ('INSERT', 'UPDATE') AND grantee IN " + mine + " AND table_schema IN " + users
				+ (sandbox ? "" : " UNION ALL SELECT '자기 테이블 ' || table_name || '의 쓰기' FROM user_tables");
		List<String> found = column(connection, sql);
		return found.isEmpty() ? null : found.getFirst();
	}

	private static String mysql(Connection connection, boolean sandbox) throws SQLException {
		// MariaDB는 FOR를 붙이면 PUBLIC에 준 권한이 빠진다
		boolean maria = Engine.of(connection) == Engine.MARIADB;
		List<String> grants = column(connection, maria ? "SHOW GRANTS" : "SHOW GRANTS FOR CURRENT_USER()");
		List<String> roles = grants.stream().map(MYSQL_ROLES::matcher).filter(Matcher::find).map(match -> match.group(1)).toList();
		if (!roles.isEmpty()) {
			grants = maria ? mariaRoleGrants(connection, roles)
					: column(connection, "SHOW GRANTS FOR CURRENT_USER() USING " + String.join(", ", roles));
		}
		for (String grant : grants) {
			Matcher match = MYSQL_GRANT.matcher(grant);
			if (!match.find()) {
				continue;
			}
			String scope = match.group(2).replace('"', '`');
			if (sandbox && scope.startsWith("`sandbox\\_")) {
				continue;
			}
			for (String privilege : COLUMNS.matcher(match.group(1)).replaceAll("").split(",")) {
				if (!MYSQL_READ_ONLY.contains(privilege.strip())) {
					return scope + "에 " + privilege.strip();
				}
			}
		}
		return null;
	}

	/** MariaDB에는 USING이 없어 역할을 하나씩 켜고 본다. 켠 역할이 물려받은 역할의 권한도 함께 나온다. */
	private static List<String> mariaRoleGrants(Connection connection, List<String> roles) throws SQLException {
		List<String> grants = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			try {
				for (String role : roles) {
					statement.execute("SET ROLE " + role);
					grants.addAll(column(connection, "SHOW GRANTS"));
				}
			}
			finally {
				statement.execute("SET ROLE NONE");
			}
		}
		return grants;
	}

	private static List<String> column(Connection connection, String sql) throws SQLException {
		List<String> values = new ArrayList<>();
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				values.add(rs.getString(1));
			}
		}
		return values;
	}

}
