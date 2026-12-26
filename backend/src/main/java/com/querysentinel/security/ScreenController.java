package com.querysentinel.security;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 배포 이미지에서는 백엔드가 화면도 제공한다. 화면 주소로 바로 들어와도 첫 파일을 준다. */
@Controller
class ScreenController {

	@GetMapping({ "/diagnose", "/diagnose/{id}", "/queries", "/queries/{id}", "/indexes", "/simulate", "/account", "/users",
			"/audit", "/teams", "/tokens" })
	String screen() {
		return "forward:/index.html";
	}

}
