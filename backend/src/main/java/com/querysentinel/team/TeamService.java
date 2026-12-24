package com.querysentinel.team;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class TeamService {

	/** 처음부터 있는 팀. SSO로 처음 온 사람도 여기로 들어온다 */
	public static final long DEFAULT_TEAM = Team.DEFAULT_ID;

	private static final String ALERT = "alert";

	private final TeamRepository teams;

	private final TeamDatabases databases;

	private final SecretBox secrets;

	private final ClusterLock locks;

	private final JdbcClient jdbc;

	private final String defaultWebhook;

	TeamService(TeamRepository teams, TeamDatabases databases, SecretBox secrets, ClusterLock locks, JdbcClient jdbc,
			QsProperties properties) {
		this.teams = teams;
		this.databases = databases;
		this.secrets = secrets;
		this.locks = locks;
		this.jdbc = jdbc;
		this.defaultWebhook = properties.schedule().alertWebhookUrl();
	}

	List<Team> findAll() {
		return teams.findAllByOrderById();
	}

	public List<Long> ids() {
		return teams.findAllByOrderById().stream().map(Team::getId).toList();
	}

	public Map<Long, String> names() {
		return teams.findAll().stream().collect(Collectors.toMap(Team::getId, Team::getName));
	}

	public String name(long id) {
		return get(id).getName();
	}

	public boolean hasOnlyDefault() {
		return teams.count() == 1;
	}

	/** 팀마다 쓸 수 있는 계정 수 */
	Map<Long, Integer> members() {
		Map<Long, Integer> members = new HashMap<>();
		jdbc.sql("SELECT team_id, COUNT(*) FROM account WHERE active = 1 GROUP BY team_id")
			.query((rs, row) -> members.put(rs.getLong(1), rs.getInt(2)))
			.list();
		return members;
	}

	Team create(String name) {
		return save(new Team(requireFree(name.strip())));
	}

	Team rename(long id, String name) {
		Team team = get(id);
		String next = name.strip();
		team.rename(next.equalsIgnoreCase(team.getName()) ? next : requireFree(next));
		return save(team);
	}

	/** 쓰고 있는 임시 스키마가 옛 DB에 남지 않게, 샌드박스 작업이 없을 때만 바꾼다. */
	Team connect(long id, ConnectionSettings settings) {
		requireOwnDatabase(id);
		try (ClusterLock.Held turn = locks.tryAcquire(ClusterLock.Name.SANDBOX, sandboxServer(id), Duration.ofSeconds(10))) {
			if (turn == null) {
				throw ApiException.conflict("샌드박스 작업이 진행 중입니다. 끝난 뒤 다시 저장하세요.");
			}
			Team team = requireOwnDatabase(id);
			String target = secrets.seal(settings.targetPassword(), TeamDatabases.purpose(team, "target"));
			String sandbox = secrets.seal(settings.sandboxPassword(), TeamDatabases.purpose(team, "sandbox"));
			databases.verify(settings);
			team.connect(settings, target, sandbox);
			return teams.save(team);
		}
	}

	/** 임시 스키마가 남을 수 있는 지금 DB 서버. 연결한 적이 없거나 꺼져 있으면 기다릴 작업도 없다. */
	private String sandboxServer(long id) {
		if (!databases.isConnected(id)) {
			return ClusterLock.GLOBAL;
		}
		try {
			return databases.of(id).target().serverId();
		}
		catch (DatabaseUnavailableException | ApiException e) {
			return ClusterLock.GLOBAL;
		}
	}

	/** @param webhookUrl 비어 있으면 알리지 않는다 */
	Team alertTo(long id, String webhookUrl) {
		Team team = requireOwnAlert(id);
		team.alertTo(webhookUrl.isEmpty() ? null : secrets.seal(webhookUrl, TeamDatabases.purpose(team, ALERT)));
		return teams.save(team);
	}

	/** 알리지 않는 팀이면 빈 문자열. 기본 팀은 도구 DB가 끊겨도 알 수 있다. */
	public String alertWebhook(long id) {
		if (id == DEFAULT_TEAM) {
			return defaultWebhook == null ? "" : defaultWebhook;
		}
		Team team = get(id);
		return team.getAlertWebhook() == null ? ""
				: secrets.open(team.getAlertWebhook(), TeamDatabases.purpose(team, ALERT));
	}

	boolean usesServerDatabase(long id) {
		return databases.usesServerDatabase(id);
	}

	private Team requireOwnDatabase(long id) {
		Team team = get(id);
		if (usesServerDatabase(id)) {
			throw ApiException.conflict("이 서버는 기본 팀의 DB를 환경변수 QS_TARGET_URL로 정합니다. 화면에서 연결하려면 그 값을 비우고 다시 띄우세요.");
		}
		return team;
	}

	private Team requireOwnAlert(long id) {
		Team team = get(id);
		if (team.isDefault()) {
			throw ApiException.conflict("기본 팀의 알림은 서버 환경변수로 정합니다.");
		}
		return team;
	}

	private Team get(long id) {
		return teams.findById(id).orElseThrow(() -> ApiException.notFound("팀을 찾을 수 없습니다: " + id));
	}

	private String requireFree(String name) {
		if (teams.existsByName(name)) {
			throw taken(name);
		}
		return name;
	}

	private Team save(Team team) {
		try {
			return teams.save(team);
		}
		catch (DataIntegrityViolationException e) {
			throw taken(team.getName());
		}
	}

	private static ApiException taken(String name) {
		return ApiException.conflict("같은 이름의 팀이 이미 있습니다: " + name);
	}

}
