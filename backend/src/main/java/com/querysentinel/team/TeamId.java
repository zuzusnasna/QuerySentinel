package com.querysentinel.team;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

/** 로그인한 사람(또는 API 토큰)의 팀 번호를 받는 컨트롤러 인자. 요청에 적힌 값이 아니라 로그인 정보에서 온다. */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@AuthenticationPrincipal(expression = "teamId", errorOnInvalidType = true)
public @interface TeamId {

}
