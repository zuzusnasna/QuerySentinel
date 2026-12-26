package com.querysentinel.advisor.ollama;

/** 로컬 LLM에서 답을 받지 못했다. 메시지는 화면에 그대로 보여준다. */
public class LlmException extends RuntimeException {

	LlmException(String message) {
		super(message);
	}

}
