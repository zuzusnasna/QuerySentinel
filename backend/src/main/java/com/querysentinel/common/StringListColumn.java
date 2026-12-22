package com.querysentinel.common;

import java.util.List;
import tools.jackson.core.type.TypeReference;

public class StringListColumn extends JsonColumn<List<String>> {

	public StringListColumn() {
		super(new TypeReference<>() {
		});
	}

}
