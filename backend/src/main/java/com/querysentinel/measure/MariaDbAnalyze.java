package com.querysentinel.measure;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MariaDB의 {@code ANALYZE FORMAT=JSON} 결과에서 실행 시간과 읽은 행 수를 뽑는다. */
record MariaDbAnalyze(double timeMs, long rowsExamined) {

	private static final JsonMapper JSON = new JsonMapper();

	static MariaDbAnalyze parse(String json) {
		JsonNode root = JSON.readTree(json);
		return new MariaDbAnalyze(root.path("query_optimization").path("r_total_time_ms").asDouble()
				+ time(root.path("query_block")), Math.round(rows(root)));
	}

	/** UNION은 바깥 블록에 시간이 없어 갈래의 시간을 더한다. 파생 테이블과 서브쿼리의 시간은 바깥 블록에 들어 있다. */
	private static double time(JsonNode block) {
		if (block.has("r_total_time_ms")) {
			return block.get("r_total_time_ms").asDouble();
		}
		double sum = 0;
		for (JsonNode child : block) {
			sum += time(child);
		}
		return sum;
	}

	/** 테이블마다 한 번에 읽은 행(r_rows)에 읽은 횟수(r_loops)를 곱해 더한다. 실행하지 않은 노드는 0이다. */
	private static double rows(JsonNode node) {
		JsonNode table = node.path("table");
		double sum = table.path("r_loops").asDouble(0) * table.path("r_rows").asDouble(0);
		for (JsonNode child : node) {
			sum += rows(child);
		}
		return sum;
	}

}
