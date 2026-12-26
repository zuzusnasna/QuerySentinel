package com.querysentinel.advisor.ollama;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.querysentinel.common.QsProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class OllamaClientTests {

	private static final JsonMapper JSON = new JsonMapper();

	@ParameterizedTest
	@CsvSource({ "127.0.0.1, true", "::1, true", "172.18.0.3, true", "192.168.0.10, true", "fd00::1, true", "8.8.8.8, false",
			"169.254.169.254, false", "2001:4860:4860::8888, false", "0.0.0.0, false" })
	void onlyPrivateAddressesAreAllowed(String address, boolean allowed) throws Exception {
		assertThat(OllamaClient.isPrivate(InetAddress.getByName(address))).isEqualTo(allowed);
	}

	@Test
	void publicAddressIsRefusedBeforeSending() {
		OllamaClient client = new OllamaClient(properties("http://8.8.8.8:11434"), JSON);
		assertThatThrownBy(() -> client.chat(List.of(), JSON.createObjectNode())).hasMessageContaining("사설망");
	}

	@ParameterizedTest
	@CsvSource({ "200, not json, 읽지 못했습니다", "400, {}, 길이를 넘었을", "404, {}, 모델이 없습니다", "500, {}, HTTP 500", "0, {}, 안에 답하지 않았습니다" })
	void brokenOllamaIsExplained(int status, String body, String expected) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/api/show", exchange -> respond(exchange, 200, "{}"));
		server.createContext("/api/chat", exchange -> {
			if (status > 0) {
				respond(exchange, status, body);
			}
		});
		server.start();
		try {
			OllamaClient client = new OllamaClient(properties("http://127.0.0.1:" + server.getAddress().getPort()), JSON);
			assertThatThrownBy(() -> client.chat(List.of(), JSON.createObjectNode())).isInstanceOf(LlmException.class).hasMessageContaining(expected);
		}
		finally {
			server.stop(0);
		}
	}

	private static void respond(HttpExchange exchange, int status, String body) throws IOException {
		exchange.sendResponseHeaders(status, body.length());
		exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
		exchange.close();
	}

	private static QsProperties properties(String url) {
		return new QsProperties(null, null, null, null, null, null, null, null, new QsProperties.Llm(true, url, "m", 1));
	}

}
