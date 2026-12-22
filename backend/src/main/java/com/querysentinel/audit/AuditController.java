package com.querysentinel.audit;

import com.querysentinel.audit.AuditLog.Entry;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuditController {

	private final AuditLog auditLog;

	AuditController(AuditLog auditLog) {
		this.auditLog = auditLog;
	}

	@GetMapping("/api/audit")
	List<Entry> list(@RequestParam(required = false) Long before, @RequestParam(defaultValue = "") String username) {
		return auditLog.find(before, username.strip());
	}

}
