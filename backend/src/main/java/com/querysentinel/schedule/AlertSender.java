package com.querysentinel.schedule;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.judge.Status;
import com.querysentinel.team.TeamService;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** 팀마다 정해 둔 Slack이나 Mattermost의 수신 웹훅으로 알린다. 외부로 나가므로 SQL과 파라미터, 오류 원문은 싣지 않는다. */
@Component
class AlertSender {

	record Change(long queryId, String name, String owner, Status before, Status after, List<String> reasons) {
	}

	private static final Logger log = LoggerFactory.getLogger(AlertSender.class);

	private static final Map<Status, String> LABELS = Map.of(Status.OK, "정상", Status.WARN, "경고", Status.FAIL, "실패");

	private final TeamService teams;

	private final String baseUrl;

	private final RestClient client;

	AlertSender(TeamService teams, QsProperties properties) {
		this.teams = teams;
		this.baseUrl = properties.schedule().baseUrl();
		SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
		requests.setConnectTimeout(Duration.ofSeconds(5));
		requests.setReadTimeout(Duration.ofSeconds(10));
		this.client = RestClient.builder().requestFactory(requests).build();
	}

	boolean send(long teamId, List<Change> changes) {
		return send(teamId, message(changes));
	}

	/** 전송에 실패하면 false. 주소는 비밀이라 로그에 쓰지 않는다. */
	boolean send(long teamId, String text) {
		try {
			String webhookUrl = teams.alertWebhook(teamId);
			if (webhookUrl.isBlank()) {
				return false;
			}
			client.post()
				.uri(URI.create(webhookUrl))
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("text", text))
				.retrieve()
				.toBodilessEntity();
			return true;
		}
		catch (RestClientException | IllegalArgumentException | ApiException e) {
			log.warn("팀 {}의 알림을 보내지 못했습니다 ({})", teamId, e.getClass().getSimpleName());
			return false;
		}
	}

	String message(List<Change> changes) {
		return changes.stream().map(this::line).collect(Collectors.joining("\n\n", "쿼리 상태가 바뀌었습니다.\n\n", ""));
	}

	private String line(Change change) {
		String reasons = change.after() == Status.OK ? "" : change.reasons()
			.stream()
			.map(reason -> "\n- " + escape(reason.startsWith("쿼리를 실행하지 못했습니다") ? "쿼리를 실행하지 못했습니다." : reason))
			.collect(Collectors.joining());
		return "*" + escape(change.name()) + "*: " + LABELS.get(change.before()) + " → " + LABELS.get(change.after())
				+ (change.owner() == null ? "" : " (담당: " + escape(change.owner()) + ")") + reasons
				+ "\n" + baseUrl + "/queries/" + change.queryId();
	}

	/** 쿼리 이름으로 멘션이나 링크를 만들 수 없게 한다. */
	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

}
