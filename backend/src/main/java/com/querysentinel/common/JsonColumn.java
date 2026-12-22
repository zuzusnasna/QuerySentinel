package com.querysentinel.common;

import jakarta.persistence.AttributeConverter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 값을 JSON 문자열 컬럼으로 저장한다. 쓰는 쪽에서 타입별로 상속한다. */
public abstract class JsonColumn<T> implements AttributeConverter<T, String> {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private final TypeReference<T> type;

	protected JsonColumn(TypeReference<T> type) {
		this.type = type;
	}

	@Override
	public String convertToDatabaseColumn(T value) {
		return value == null ? null : MAPPER.writeValueAsString(value);
	}

	@Override
	public T convertToEntityAttribute(String json) {
		return json == null ? null : MAPPER.readValue(json, type);
	}

}
