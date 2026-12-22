package com.querysentinel.experiment;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.querysentinel.common.JsonColumn;
import com.querysentinel.common.StringListColumn;
import com.querysentinel.sandbox.QueryImpact;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

/** 실제로 일어나기 전에 샌드박스에서 해 보는 실험. 스키마 변경이거나 데이터 증가다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Experiment {

	public enum Kind {

		DDL, GROWTH

	}

	public enum Status {

		PENDING, RUNNING, DONE, FAILED, SKIPPED;

		static final Set<Status> IN_PROGRESS = EnumSet.of(PENDING, RUNNING);

	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@JsonIgnore
	private Long teamId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Kind kind;

	/** 스키마 변경일 때만 있다. */
	@Column(columnDefinition = "longtext")
	private String ddl;

	/** 데이터 증가일 때만 있다. */
	private Integer factor;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Status status = Status.PENDING;

	@Convert(converter = ImpactsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<QueryImpact> impacts;

	/** 결과를 읽을 때 알아야 할 한계 */
	@Convert(converter = StringListColumn.class)
	@Column(columnDefinition = "longtext")
	private List<String> notes = List.of();

	private Long indexSizeBytes;

	private Double writeBeforeMs;

	private Double writeAfterMs;

	@Column(columnDefinition = "longtext")
	private String message;

	private LocalDateTime createdAt = LocalDateTime.now();

	private LocalDateTime finishedAt;

	/** 이 작업을 맡은 서버 */
	private String instanceId;

	static Experiment ddl(String ddl) {
		Experiment experiment = new Experiment();
		experiment.kind = Kind.DDL;
		experiment.ddl = ddl;
		return experiment;
	}

	static Experiment growth(int factor) {
		Experiment experiment = new Experiment();
		experiment.kind = Kind.GROWTH;
		experiment.factor = factor;
		return experiment;
	}

	void assignTo(long teamId, String instanceId) {
		this.teamId = teamId;
		this.instanceId = instanceId;
	}

	void start() {
		this.status = Status.RUNNING;
	}

	void complete(List<QueryImpact> impacts, List<String> notes) {
		this.impacts = impacts;
		this.notes = notes;
		finish(Status.DONE, null);
	}

	void recordCost(long indexSizeBytes, Double writeBeforeMs, Double writeAfterMs) {
		this.indexSizeBytes = indexSizeBytes;
		this.writeBeforeMs = writeBeforeMs;
		this.writeAfterMs = writeAfterMs;
	}

	void finish(Status status, String message) {
		this.status = status;
		this.message = message;
		this.finishedAt = LocalDateTime.now();
	}

	static class ImpactsColumn extends JsonColumn<List<QueryImpact>> {

		ImpactsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
