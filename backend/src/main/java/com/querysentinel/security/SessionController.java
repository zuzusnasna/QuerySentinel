package com.querysentinel.security;

import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SessionController {

	/** 화면이 로그인 창을 띄울지 정한다. 이 응답에 CSRF 쿠키도 함께 실린다. */
	@GetMapping("/api/session")
	Session session(Principal principal) {
		return new Session(principal != null);
	}

	record Session(boolean authenticated) {
	}

}
