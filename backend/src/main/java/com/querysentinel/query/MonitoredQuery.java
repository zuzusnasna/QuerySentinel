package com.querysentinel.query;

import com.querysentinel.common.JsonColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MonitoredQuery {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long teamId;

	private String name;

	@Column(columnDefinition = "longtext")
	private String sqlText;

	@Convert(converter = ParamsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<Object> params;

	/** 파라미터를 채운, 실제로 측정하는 SQL */
	@Column(columnDefinition = "longtext")
	private String executableSql;

	/** 추가로 재는 파라미터 세트. 없으면 null */
	@Convert(converter = VariantsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<QueryVariant> extraVariants;

	/** 이 시간을 넘으면 경고나 실패로 본다. 정하지 않았으면 null */
	private Double warnMs;

	private Double failMs;

	/** 알림에 함께 적는 담당자 */
	private String owner;

	private boolean active = true;

	private LocalDateTime createdAt = LocalDateTime.now();

	/** @param variants 하나 이상. 첫 번째가 대표 세트다 */
	public MonitoredQuery(long teamId, String name, String sqlText, List<QueryVariant> variants) {
		this.teamId = teamId;
		this.name = name;
		this.sqlText = sqlText;
		this.params = variants.getFirst().params();
		this.executableSql = variants.getFirst().sql();
		this.extraVariants = variants.size() == 1 ? null : variants.subList(1, variants.size());
	}

	/** 대표 세트를 포함한 모든 파라미터 세트. 순서가 곧 variant 번호다. */
	public List<QueryVariant> variants() {
		List<QueryVariant> all = new ArrayList<>(List.of(new QueryVariant(params, executableSql)));
		if (extraVariants != null) {
			all.addAll(extraVariants);
		}
		return all;
	}

	public String sql(int variant) {
		return variants().get(variant).sql();
	}

	void configure(Double warnMs, Double failMs, String owner) {
		this.warnMs = warnMs;
		this.failMs = failMs;
		this.owner = owner;
	}

	void deactivate() {
		this.active = false;
	}

	static class VariantsColumn extends JsonColumn<List<QueryVariant>> {

		VariantsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

	static class ParamsColumn extends JsonColumn<List<Object>> {

		ParamsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
