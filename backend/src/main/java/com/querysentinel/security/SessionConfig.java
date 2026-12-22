package com.querysentinel.security;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

/** 읽기만 하는 요청까지 세션의 마지막 접속 시각을 DB에 쓰면 가장 큰 부하가 되므로, 1분에 한 번만 쓴다. */
@Configuration
class SessionConfig {

	private static final Duration WRITE_EVERY = Duration.ofMinutes(1);

	/** 저장소 빈을 따로 두면 Spring Boot가 자기 것을 만들지 않으므로, 만들어진 것을 감싼다. */
	@Bean
	static BeanPostProcessor quietSessions() {
		return new BeanPostProcessor() {

			@Override
			public Object postProcessAfterInitialization(Object bean, String name) {
				return bean instanceof JdbcIndexedSessionRepository jdbc ? new QuietSessions<>(jdbc) : bean;
			}

		};
	}

	static class QuietSessions<S extends Session> implements SessionRepository<QuietSession<?>> {

		private final SessionRepository<S> sessions;

		QuietSessions(SessionRepository<S> sessions) {
			this.sessions = sessions;
		}

		@Override
		public QuietSession<?> createSession() {
			return new QuietSession<>(sessions.createSession());
		}

		@Override
		@SuppressWarnings("unchecked")
		public void save(QuietSession<?> session) {
			sessions.save((S) session.session);
		}

		@Override
		public QuietSession<?> findById(String id) {
			S found = sessions.findById(id);
			return found == null ? null : new QuietSession<>(found);
		}

		@Override
		public void deleteById(String id) {
			sessions.deleteById(id);
		}

	}

	static class QuietSession<S extends Session> implements Session {

		private final S session;

		QuietSession(S session) {
			this.session = session;
		}

		@Override
		public void setLastAccessedTime(Instant time) {
			if (session.getLastAccessedTime().plus(WRITE_EVERY).isBefore(time)) {
				session.setLastAccessedTime(time);
			}
		}

		@Override
		public Instant getLastAccessedTime() {
			return session.getLastAccessedTime();
		}

		@Override
		public String getId() {
			return session.getId();
		}

		@Override
		public String changeSessionId() {
			return session.changeSessionId();
		}

		@Override
		public <T> T getAttribute(String name) {
			return session.getAttribute(name);
		}

		@Override
		public Set<String> getAttributeNames() {
			return session.getAttributeNames();
		}

		@Override
		public void setAttribute(String name, Object value) {
			session.setAttribute(name, value);
		}

		@Override
		public void removeAttribute(String name) {
			session.removeAttribute(name);
		}

		@Override
		public Instant getCreationTime() {
			return session.getCreationTime();
		}

		@Override
		public void setMaxInactiveInterval(Duration interval) {
			session.setMaxInactiveInterval(interval);
		}

		@Override
		public Duration getMaxInactiveInterval() {
			return session.getMaxInactiveInterval();
		}

		@Override
		public boolean isExpired() {
			return session.isExpired();
		}

	}

}
