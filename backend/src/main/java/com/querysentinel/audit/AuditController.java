package com.querysentinel.audit;

import com.querysentinel.account.LoginUser;
import com.querysentinel.audit.AuditLog.Entry;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
	List<Entry> list(@AuthenticationPrincipal LoginUser user, @RequestParam(required = false) Long before, @RequestParam(defaultValue = "") String username) {
		return auditLog.find(user.getTeamId(), user.isOperator(), before, username.strip());
	}

}
