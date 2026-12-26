package com.querysentinel.advisor.ollama;

import com.querysentinel.common.QsProperties;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 로컬 Ollama 호출. 쿼리와 스키마가 밖으로 나가지 않게, 공인 주소와 Ollama 클라우드 모델이면 보내기 전에 거부한다. */
@Component
public class OllamaClient {

	public record Message(String role, String content) {
	}

	/** 예시까지 넣은 질문이 4,000토큰쯤이다. 기본값(4096)이면 답을 쓰는 도중에 앞부분이 잘린다. */
	private static final int CONTEXT_TOKENS = 8192;

	private static final int MAX_ANSWER_TOKENS = 1500;

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	private static final Duration SHOW_TIMEOUT = Duration.ofSeconds(30);

	/** 화면이 기다리므로 짧게 확인한다. */
	private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);

	private final QsProperties.Llm settings;

	private final JsonMapper json;

	/** 시스템 프록시를 거치지 않고, 리다이렉트도 따라가지 않는다. */
	private final HttpClient http = HttpClient.newBuilder()
		.connectTimeout(CONNECT_TIMEOUT)
		.proxy(HttpClient.Builder.NO_PROXY)
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();

	public OllamaClient(QsProperties properties, JsonMapper json) {
		this.settings = properties.llm();
		this.json = json;
	}

	/** @param format 답이 따라야 할 JSON 스키마 */
	public String chat(List<Message> messages, JsonNode format) {
		URI base = localBase();
		requireLocalModel(base, SHOW_TIMEOUT);
		// truncate, shift: 창을 넘으면 앞부분을 몰래 버리지 말고 오류를 내게 한다
		JsonNode answer = post(base, "/api/chat",
				Map.of("model", settings.model(), "stream", false, "truncate", false, "shift", false, "format", format,
						"options", Map.of("temperature", 0, "num_ctx", CONTEXT_TOKENS, "num_predict", MAX_ANSWER_TOKENS),
						"messages", messages),
				Duration.ofSeconds(settings.timeoutSeconds()));
		return answer.path("message").path("content").asString("");
	}

	/** @return 지금 물을 수 없는 이유. 물을 수 있으면 null */
	String problem() {
		try {
			requireLocalModel(localBase(), PROBE_TIMEOUT);
			return null;
		}
		catch (LlmException e) {
			return e.getMessage();
		}
	}

	private void requireLocalModel(URI base, Duration timeout) {
		JsonNode model = post(base, "/api/show", Map.of("model", settings.model()), timeout);
		if (!model.path("remote_host").asString("").isEmpty() || !model.path("remote_model").asString("").isEmpty()) {
			throw new LlmException("Ollama 클라우드 모델은 쿼리를 외부로 보내므로 쓸 수 없습니다: " + settings.model());
		}
	}

	private URI localBase() {
		try {
			URI base = URI.create(settings.url());
			if (base.getHost() == null || !List.of("http", "https").contains(base.getScheme())) {
				throw new LlmException("QS_LLM_URL이 올바른 주소가 아닙니다.");
			}
			for (InetAddress address : InetAddress.getAllByName(base.getHost())) {
				if (!isPrivate(address)) {
					throw new LlmException("QS_LLM_URL이 이 PC나 사설망의 주소가 아니어서 쿼리를 보내지 않았습니다.");
				}
			}
			return base;
		}
		catch (IllegalArgumentException e) {
			throw new LlmException("QS_LLM_URL이 올바른 주소가 아닙니다.");
		}
		catch (UnknownHostException e) {
			throw new LlmException("QS_LLM_URL의 호스트를 찾을 수 없습니다.");
		}
	}

	public static boolean isPrivate(InetAddress address) {
		byte[] bytes = address.getAddress();
		boolean uniqueLocalV6 = bytes.length == 16 && (bytes[0] & 0xFE) == 0xFC;
		return address.isLoopbackAddress() || address.isSiteLocalAddress() || uniqueLocalV6;
	}

	private JsonNode post(URI base, String path, Object body, Duration timeout) {
		HttpRequest request = HttpRequest.newBuilder(base.resolve(path))
			.timeout(timeout)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
			.build();
		try {
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 404) {
				throw new LlmException("Ollama에 모델이 없습니다. 먼저 받으세요: ollama pull " + settings.model());
			}
			if (response.statusCode() == 400) {
				throw new LlmException("Ollama가 요청을 거부했습니다. 쿼리와 스키마가 모델이 읽을 수 있는 길이를 넘었을 수 있습니다.");
			}
			if (response.statusCode() != 200) {
				throw new LlmException("Ollama가 오류를 돌려줬습니다 (HTTP " + response.statusCode() + ").");
			}
			return json.readTree(response.body());
		}
		catch (HttpTimeoutException e) {
			throw new LlmException("Ollama가 " + timeout.toSeconds() + "초 안에 답하지 않았습니다.");
		}
		catch (IOException e) {
			throw new LlmException("Ollama에 연결하지 못했습니다. 켜져 있는지 확인하세요.");
		}
		catch (JacksonException e) {
			throw new LlmException("Ollama의 응답을 읽지 못했습니다.");
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new LlmException("서버가 꺼져 답을 기다리지 못했습니다.");
		}
	}

}
