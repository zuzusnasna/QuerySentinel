package com.querysentinel.measure;

import com.querysentinel.common.JsonColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Measurement {

	public enum Kind {

		BASELINE, CURRENT, SANDBOX_BEFORE, SANDBOX_AFTER

	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long queryId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Kind kind;

	/** 실행 시간 중앙값 */
	private double execTimeMs;

	private long rowsExamined;

	private long rowsReturned;

	@Convert(converter = PlanColumn.class)
	@Column(columnDefinition = "longtext")
	private List<PlanRow> plan;

	/** EXPLAIN ANALYZE 출력. 실행하지 못하면 null */
	@Column(columnDefinition = "longtext")
	private String analyzeTree;

	/** 측정 시점에 있던 인덱스. 나중에 사라진 인덱스를 찾는 데 쓴다. */
	@Convert(converter = IndexesColumn.class)
	@Column(columnDefinition = "longtext")
	private List<IndexInfo> indexes;

	private int sampleCount;

	private LocalDateTime measuredAt = LocalDateTime.now();

	public Measurement(Long queryId, Kind kind, MeasuredValues values) {
		this.queryId = queryId;
		this.kind = kind;
		this.execTimeMs = values.execTimeMs();
		this.rowsExamined = values.rowsExamined();
		this.rowsReturned = values.rowsReturned();
		this.plan = values.plan();
		this.analyzeTree = values.analyzeTree();
		this.indexes = values.indexes();
		this.sampleCount = values.sampleCount();
	}

	static class PlanColumn extends JsonColumn<List<PlanRow>> {

		PlanColumn() {
			super(new TypeReference<>() {
			});
		}

	}

	static class IndexesColumn extends JsonColumn<List<IndexInfo>> {

		IndexesColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
