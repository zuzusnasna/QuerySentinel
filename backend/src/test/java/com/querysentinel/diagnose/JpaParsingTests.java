package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 실제 Spring Data 프로젝트에서 해석하지 못했던 모양들. */
class JpaParsingTests {

	private static final String HEAD = "import jakarta.persistence.Entity;\n";

	private static final SourceFile EVENT = java("Event", HEAD + """
			@Entity
			class Event { @Id Long id; Instant receivedAt; Long participantId; }
			""");

	private static final SourceFile PARTICIPANT = java("Participant", HEAD + """
			@Entity
			class Participant { @Id Long id; @ManyToOne Session session; }
			""");

	private static final SourceFile SESSION = java("Session", HEAD + """
			@Entity
			class Session { @Id Long id; Boolean serverVision; }
			""");

	@Test
	void readsAnEntityWhoseAnnotationNamesAClass() {
		ProjectQueries queries = parse(java("Page", HEAD + """
				@Entity
				@IdClass(Page.Key.class)
				class Page { @Id Long fileId; @Id Integer number; static class Key {} }
				"""), repository("Page", "List<Page> findByFileId(Long fileId);"));

		assertThat(queries.found()).extracting(FoundQuery::sql).containsExactly("SELECT * FROM page WHERE file_id = ?");
	}

	@Test
	void convertsAFullyQualifiedEntityAfterAComma() {
		ProjectQueries queries = parse(EVENT, PARTICIPANT, SESSION, repository("Event", """
				@Query("select e from Event e, com.example.exam.Participant p where p.id = e.participantId")
				List<Event> joined();
				"""));

		assertThat(queries.unsupported()).isZero();
		assertThat(queries.found()).singleElement()
			.extracting(FoundQuery::sql)
			.asString()
			.contains("CROSS JOIN participant p")
			.doesNotContain("com.example");
	}

	@Test
	void sortsWithoutAConditionWhenTheNameHasNone() {
		ProjectQueries queries = parse(EVENT, repository("Event", """
				List<Event> findAllByOrderByReceivedAtDesc();
				List<Event> findTop20ByOrderByIdDesc();
				"""));

		assertThat(queries.found()).extracting(FoundQuery::sql)
			.containsExactly("SELECT * FROM event ORDER BY received_at DESC", "SELECT * FROM event ORDER BY id DESC LIMIT 20");
	}

	@Test
	void ignoresDefaultMethodsAndTheCallsInsideThem() {
		ProjectQueries queries = parse(EVENT, repository("Event", """
				@Query("select count(e) from Event e where e.participantId = :id")
				long countByOwner(Long id);

				default long countByOwner() {
					return countByOwner(1L);
				}
				"""));

		assertThat(queries.unsupported()).isZero();
		assertThat(queries.found()).hasSize(1);
	}

	@Test
	void joinsAnAssociationInsideTheSubqueryThatDeclaresItsAlias() {
		ProjectQueries queries = parse(EVENT, PARTICIPANT, SESSION, repository("Event", """
				@Query("select e from Event e where e.receivedAt >= :since "
						+ "and e.participantId in (select p.id from Participant p where p.session.serverVision = true) "
						+ "order by e.receivedAt")
				List<Event> recent(Instant since);
				"""));

		assertThat(queries.unsupported()).isZero();
		assertThat(queries.found()).singleElement()
			.extracting(FoundQuery::sql)
			.asString()
			.containsIgnoringCase("from participant p JOIN session p_session ON p.session_id = p_session.id where p_session.server_vision")
			.containsIgnoringCase("where e.received_at >= ?");
	}

	private static SourceFile java(String name, String text) {
		return new SourceFile(name + ".java", text);
	}

	private static SourceFile repository(String entity, String body) {
		return java(entity + "Repository",
				"interface " + entity + "Repository extends JpaRepository<" + entity + ", Long> {\n" + body + "\n}");
	}

	private static ProjectQueries parse(SourceFile... files) {
		List<SourceFile> list = List.of(files);
		return new ProjectQueries(list, new JpaModel(list));
	}

}
