package com.querysentinel.team;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.sandbox.OracleSandbox;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

/** 팀마다 자기 DB에만 연결한다. 연결은 처음 쓸 때 만들어 다시 쓴다. */
@Component
public class TeamDatabases {

	private record Opened(int version, TeamDatabase database) {
	}

	private final TeamRepository teams;

	private final SecretBox secrets;

	/** 서버 환경변수로 정한 기본 팀의 DB. 정하지 않았으면 null이고, 기본 팀도 화면에서 연결한다 */
	private final TeamDatabase defaultDatabase;

	private final Map<Long, Opened> opened = new HashMap<>();

	/** 환경변수로 정한 계정의 권한이 과하지 않다고 확인했는지 */
	private volatile boolean defaultChecked;

	TeamDatabases(TeamRepository teams, SecretBox secrets, QsProperties properties) {
		this.teams = teams;
		this.secrets = secrets;
		var target = properties.target();
		var sandbox = properties.sandbox();
		this.defaultDatabase = target.url().isBlank() ? null : new TeamDatabase(
				new SqlDatabase("target", target.url(), target.username(), target.password(), true), target.schema(),
				new SqlDatabase("sandbox", sandbox.url(), sandbox.username(), sandbox.password(), false));
	}

	/** 환경변수로 정한 DB를 쓰는 팀인지 */
	boolean usesServerDatabase(long teamId) {
		return teamId == Team.DEFAULT_ID && defaultDatabase != null;
	}

	public boolean isConnected(long teamId) {
		return usesServerDatabase(teamId) || teams.findById(teamId).map(Team::getHost).isPresent();
	}

	/** 연결하지 않은 팀이면 MySQL로 본다. */
	public Engine engine(long teamId) {
		return isConnected(teamId) ? of(teamId).engine() : Engine.MYSQL;
	}

	/** DB가 있는 모든 팀 */
	public List<Long> connected() {
		return teams.findAllByOrderById()
			.stream()
			.filter(team -> usesServerDatabase(team.getId()) || team.getHost() != null)
			.map(Team::getId)
			.toList();
	}

	/** 연결하지 않은 팀이면 409. 기본 팀의 DB로 대신하지 않는다. */
	public TeamDatabase of(long teamId) {
		if (usesServerDatabase(teamId)) {
			requireReadOnlyDefault();
			return defaultDatabase;
		}
		Team team = teams.findById(teamId)
			.filter(found -> found.getHost() != null)
			.orElseThrow(() -> ApiException.conflict("이 팀에 연결된 DB가 없습니다. 운영 권한 계정이 팀 화면에서 연결할 수 있습니다."));
		return current(team);
	}

	/**
	 * 화면에서 연결할 때와 같은 권한 검사를 환경변수의 계정에도 한다. 과하면 쓰지 않는다. DB가 꺼져 있으면 앱은 그대로 두고 다음에
	 * 다시 본다.
	 */
	private void requireReadOnlyDefault() {
		if (defaultChecked) {
			return;
		}
		try (Connection target = defaultDatabase.target().open(); Connection sandbox = defaultDatabase.sandbox().open()) {
			AccountPrivileges.requireReadOnly(target, "대상", false);
			AccountPrivileges.requireReadOnly(sandbox, "샌드박스", true);
			defaultChecked = true;
		}
		catch (DatabaseUnavailableException e) {
			// 접속하지 못했으면 쓰려는 곳에서 그대로 실패한다
		}
		catch (SQLException e) {
			throw new DatabaseUnavailableException("target", e);
		}
	}

	/** 다른 서버에서 연결을 바꿨을 수 있어, 저장된 버전이 더 새것이면 다시 연결한다. */
	private synchronized TeamDatabase current(Team team) {
		Opened known = opened.get(team.getId());
		if (known != null && known.version() >= team.getConnectionVersion()) {
			return known.database();
		}
		TeamDatabase database = connect(new ConnectionSettings(team.getEngine(), team.getDatabaseName(), team.getHost(), team.getPort(), team.getSchemaName(),
				team.getTargetUsername(), secrets.open(team.getTargetPassword(), purpose(team, "target")),
				team.getSandboxUsername(), secrets.open(team.getSandboxPassword(), purpose(team, "sandbox")),
				team.isInsecureTransport()));
		opened.put(team.getId(), new Opened(team.getConnectionVersion(), database));
		if (known != null) {
			known.database().close();
		}
		return database;
	}

	static String purpose(Team team, String field) {
		return "team:" + team.getId() + ":" + field;
	}

	private static TeamDatabase connect(ConnectionSettings settings) {
		return new TeamDatabase(
				new SqlDatabase("target", settings.url(), settings.targetUsername(), settings.targetPassword(), true),
				settings.schema(),
				new SqlDatabase("sandbox", settings.url(), settings.sandboxUsername(), settings.sandboxPassword(), false));
	}

	/** 두 계정으로 실제로 접속해, 측정과 샌드박스에 필요한 권한이 있고 그보다 많지는 않은지 본다. */
	void verify(ConnectionSettings settings) {
		try (TeamDatabase database = connect(settings)) {
			verifyReads(database.target(), settings.schema(), "대상", false);
			verifyReads(database.sandbox(), settings.schema(), "샌드박스", true);
			if (database.engine() == Engine.ORACLE) {
				OracleSandbox.verify(database.sandbox(), settings.schema());
				return;
			}
			try (Connection connection = database.sandbox().open(); Statement statement = connection.createStatement()) {
				String kind = database.engine() == Engine.POSTGRES ? "SCHEMA" : "DATABASE";
				statement.execute("DROP " + kind + " IF EXISTS sandbox_0");
				statement.execute("CREATE " + kind + (database.engine() == Engine.SQLSERVER ? "" : " IF NOT EXISTS") + " sandbox_0");
				statement.execute("DROP " + kind + " IF EXISTS sandbox_0");
			}
			catch (SQLException e) {
				throw ApiException.badRequest("샌드박스 계정이 sandbox_* 스키마를 만들 수 없습니다: " + e.getMessage());
			}
		}
		catch (DatabaseUnavailableException e) {
			throw ApiException.badRequest("DB에 연결할 수 없습니다: " + NestedExceptionUtils.getMostSpecificCause(e).getMessage());
		}
	}

	private static void verifyReads(SqlDatabase database, String schema, String account, boolean sandbox) {
		boolean postgres = database.engine() == Engine.POSTGRES;
		try (Connection connection = database.open();
				PreparedStatement tables = connection.prepareStatement(postgres
						? "SELECT COUNT(*) FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace WHERE n.nspname = ? "
								+ "AND t.relkind IN ('r', 'p') AND has_schema_privilege(n.oid, 'USAGE') AND has_table_privilege(t.oid, 'SELECT')"
						: database.engine() == Engine.ORACLE ? "SELECT COUNT(*) FROM all_tables WHERE owner = UPPER(?)"
						: "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE'");
				Statement statement = connection.createStatement()) {
			AccountPrivileges.requireReadOnly(connection, account, sandbox);
			// 쿼리의 스키마 없는 이름은 계정의 기본 스키마에서 찾는다
			if (!sandbox && database.engine() == Engine.SQLSERVER) {
				try (ResultSet rs = statement.executeQuery("SELECT SCHEMA_NAME()")) {
					rs.next();
					if (!schema.equalsIgnoreCase(rs.getString(1))) {
						throw ApiException.badRequest("대상 계정의 기본 스키마(DEFAULT_SCHEMA)가 " + schema + "여야 합니다. 지금은 " + rs.getString(1) + "입니다.");
					}
				}
			}
			tables.setString(1, schema);
			try (ResultSet rs = tables.executeQuery()) {
				rs.next();
				if (rs.getInt(1) == 0) {
					throw ApiException.badRequest(account + " 계정으로 볼 수 있는 테이블이 " + schema + " 스키마에 없습니다.");
				}
			}
			// MariaDB는 ANALYZE의 값으로 재므로 performance_schema가 필요 없다
			if (Engine.of(connection) == Engine.MYSQL) {
				statement.execute("SELECT 1 FROM performance_schema.events_statements_history LIMIT 1");
			}
		}
		catch (SQLException e) {
			throw ApiException.badRequest(account + " 계정의 권한이 부족합니다: " + e.getMessage());
		}
	}

	@PreDestroy
	synchronized void close() {
		if (defaultDatabase != null) {
			defaultDatabase.close();
		}
		opened.values().forEach(each -> each.database().close());
	}

}
