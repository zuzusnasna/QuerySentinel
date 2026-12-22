package com.querysentinel.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 로그인 버튼이 여는 주소. SSO 서버에 닿지 않으면 오류 화면 대신 로그인 화면으로 돌려보낸다. */
@Controller
class SsoController {

	private static final Logger log = LoggerFactory.getLogger(SsoController.class);

	private final ClientRegistrationRepository registrations;

	SsoController(ClientRegistrationRepository registrations) {
		this.registrations = registrations;
	}

	@GetMapping("/api/sso")
	String start() {
		try {
			return registrations.findByRegistrationId(SsoConfig.ID) == null ? "redirect:/"
					: "redirect:/api/sso/start/" + SsoConfig.ID;
		}
		catch (RuntimeException e) {
			log.error("SSO 서버의 설정을 읽지 못했습니다. QS_SSO_ISSUER와 네트워크를 확인하세요.", e);
			return "redirect:/?sso=unavailable";
		}
	}

}
