package com.querysentinel.slowlog;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.team.TeamId;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SlowLogController {

	private final SlowLogService service;

	SlowLogController(SlowLogService service) {
		this.service = service;
	}

	@PostMapping(path = "/api/slow-log", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	SlowLogService.Result read(@TeamId long teamId, InputStream log) throws IOException {
		SlowLogService.Result result = service.read(teamId, log);
		AuditLog.note(result.read() + "건 읽음");
		return result;
	}

}
