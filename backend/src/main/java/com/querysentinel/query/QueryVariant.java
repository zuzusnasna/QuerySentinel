package com.querysentinel.query;

import java.util.List;

/** 파라미터 한 세트와, 그 값을 채운 SQL */
public record QueryVariant(List<Object> params, String sql) {
}
