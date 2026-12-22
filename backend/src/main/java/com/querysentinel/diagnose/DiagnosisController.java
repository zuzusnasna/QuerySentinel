package com.querysentinel.diagnose;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.diagnose.DiagnosisStore.Diagnosis;
import com.querysentinel.diagnose.DiagnosisStore.Summary;
import com.querysentinel.team.TeamId;
import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import java.sql.SQLException;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/diagnoses")
class DiagnosisController {

	private static final int MAX_NAME = 200;

	private final DiagnosisService service;

	private final DiagnosisStore store;

	DiagnosisController(DiagnosisService service, DiagnosisStore store) {
		this.service = service;
		this.store = store;
	}

	/** 연결된 DB의 스키마와 실행 통계를 본다. 쿼리를 실행하지 않는다. */
	@PostMapping("/database")
	Diagnosis database(@TeamId long teamId, Principal principal) throws SQLException {
		return store.save(teamId, "연결된 DB", principal.getName(), service.database(teamId));
	}

	/** @param name 파일 이름. 확장자로 zip인지 .sql인지 구분한다 */
	@PostMapping(path = "/project", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	Diagnosis project(@TeamId long teamId, @RequestParam String name, InputStream upload, Principal principal)
			throws IOException, SQLException {
		String shown = name.substring(0, Math.min(name.length(), MAX_NAME));
		AuditLog.note(shown);
		return store.save(teamId, shown, principal.getName(), service.project(teamId, name, upload));
	}

	/** 새것부터. 팀마다 최근 20건만 남는다. */
	@GetMapping
	List<Summary> recent(@TeamId long teamId) {
		return store.recent(teamId);
	}

	@GetMapping("/{id}")
	Diagnosis get(@TeamId long teamId, @PathVariable long id) {
		return store.get(teamId, id);
	}

}
