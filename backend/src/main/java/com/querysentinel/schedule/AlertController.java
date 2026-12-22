package com.querysentinel.schedule;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.ApiException;
import com.querysentinel.judge.CheckResult;
import com.querysentinel.judge.CheckResultRepository;
import com.querysentinel.judge.Status;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamId;
import com.querysentinel.team.TeamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.security.Principal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class AlertController {

	private final QueryService queries;

	private final CheckResultRepository checks;

	private final AlertMutes mutes;

	private final TeamService teams;

	private final AlertSender alerts;

	AlertController(QueryService queries, CheckResultRepository checks, AlertMutes mutes, TeamService teams,
			AlertSender alerts) {
		this.queries = queries;
		this.checks = checks;
		this.mutes = mutes;
		this.teams = teams;
		this.alerts = alerts;
	}

	@PutMapping("/queries/{id}/mute")
	AlertMutes.Mute mute(@TeamId long teamId, @PathVariable long id, @Valid @RequestBody MuteRequest request,
			Principal login) {
		AuditLog.note(queries.get(teamId, id).getName() + " " + request.days() + "일");
		Status now = checks.findFirstByQueryIdOrderByIdDesc(id).map(CheckResult::getStatus).orElse(Status.OK);
		if (now == Status.OK) {
			throw ApiException.conflict("경고나 실패인 쿼리만 알림을 끌 수 있습니다.");
		}
		AlertMutes.Mute mute = new AlertMutes.Mute(now,
				LocalDateTime.now().plusDays(request.days()).truncatedTo(ChronoUnit.MILLIS), login.getName());
		mutes.mute(id, mute);
		return mute;
	}

	@DeleteMapping("/queries/{id}/mute")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void unmute(@TeamId long teamId, @PathVariable long id) {
		AuditLog.note(queries.get(teamId, id).getName());
		mutes.unmute(id);
	}

	/** 저장한 주소로 시험 알림을 보낸다. 주소가 틀렸는지 장애가 나기 전에 알 수 있다. */
	@PostMapping("/teams/{id}/alert/test")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void test(@PathVariable long id) {
		if (teams.alertWebhook(id).isBlank()) {
			throw ApiException.conflict("알림 주소가 없습니다. 먼저 알림을 설정하세요.");
		}
		if (!alerts.send(id, "QuerySentinel 시험 알림입니다. 이 메시지가 보이면 알림이 정상입니다.")) {
			throw ApiException.conflict("시험 알림을 보내지 못했습니다. 알림 주소와 네트워크를 확인하세요.");
		}
	}

	record MuteRequest(@Min(1) @Max(30) int days) {
	}

}
