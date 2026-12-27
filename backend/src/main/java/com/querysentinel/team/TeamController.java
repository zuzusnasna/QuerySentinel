package com.querysentinel.team;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.Engine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 팀 관리. 운영 권한만 쓸 수 있다. 비밀번호와 웹훅 주소는 돌려주지 않는다. */
@RestController
@RequestMapping("/api/teams")
class TeamController {

	private final TeamService service;

	TeamController(TeamService service) {
		this.service = service;
	}

	@GetMapping
	List<TeamResponse> list() {
		Map<Long, Integer> members = service.members();
		return service.findAll().stream().map(team -> TeamResponse.from(team, members, service.usesServerDatabase(team.getId()))).toList();
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	TeamResponse create(@Valid @RequestBody TeamName request) {
		return respond(service.create(request.name()), null);
	}

	@PutMapping("/{id}")
	TeamResponse rename(@PathVariable long id, @Valid @RequestBody TeamName request) {
		return respond(service.rename(id, request.name()), null);
	}

	@PutMapping("/{id}/connection")
	TeamResponse connect(@PathVariable long id, @Valid @RequestBody ConnectionSettings request) {
		AuditLog.note(request.toString());
		return respond(service.connect(id, request), request.toString());
	}

	@PutMapping("/{id}/alert")
	TeamResponse alert(@PathVariable long id, @Valid @RequestBody Alert request) {
		return respond(service.alertTo(id, request.webhookUrl()), request.webhookUrl().isEmpty() ? "알림 끔" : "알림 켬");
	}

	private TeamResponse respond(Team team, String detail) {
		AuditLog.note(team.getName() + (detail == null ? "" : " " + detail));
		return TeamResponse.from(team, service.members(), service.usesServerDatabase(team.getId()));
	}

	record TeamName(@NotBlank @Size(max = 50) String name) {
	}

	record Alert(@NotNull @Size(max = 2000) @Pattern(regexp = "|https://\\S+",
			message = "https로 시작하는 주소만 쓸 수 있습니다") String webhookUrl) {

		/** 웹훅 주소는 비밀이라 로그에 남기지 않는다. */
		@Override
		public String toString() {
			return "Alert";
		}

	}

	record Connection(Engine engine, String database, String host, int port, String schema, String targetUsername, String sandboxUsername,
			boolean insecureTransport) {
	}

	/**
	 * @param serverDatabase 기본 팀이 환경변수의 DB를 쓰는지
	 * @param connection 화면에서 연결한 적이 없으면 null
	 */
	record TeamResponse(long id, String name, LocalDateTime createdAt, int members, boolean isDefault,
			boolean serverDatabase, Connection connection, boolean alertSet) {

		static TeamResponse from(Team team, Map<Long, Integer> members, boolean serverDatabase) {
			return new TeamResponse(team.getId(), team.getName(), team.getCreatedAt(),
					members.getOrDefault(team.getId(), 0), team.isDefault(), serverDatabase,
					team.getHost() == null ? null
							: new Connection(team.getEngine() == null ? Engine.MYSQL : team.getEngine(), team.getDatabaseName(), team.getHost(), team.getPort(), team.getSchemaName(), team.getTargetUsername(),
									team.getSandboxUsername(), team.isInsecureTransport()),
					team.getAlertWebhook() != null);
		}

	}

}
