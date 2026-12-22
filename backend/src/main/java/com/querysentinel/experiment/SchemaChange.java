package com.querysentinel.experiment;

import static com.querysentinel.common.DdlSyntax.ADD_INDEX;
import static com.querysentinel.common.DdlSyntax.CREATE_INDEX;
import static com.querysentinel.common.DdlSyntax.NAME;

import com.querysentinel.common.DdlSyntax;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 샌드박스에서 시험할 수 있는 스키마 변경 한 문장. 허용한 형태가 아니면 만들 수 없다. */
record SchemaChange(String table, String ddl) {

	private static final int MAX_LENGTH = 2000;

	private static final String LITERAL = "(?:NULL|-?\\d+(?:\\.\\d+)?|'[^'\\\\]*'|CURRENT_TIMESTAMP)";

	private static final String COLUMN_TYPE = "[A-Za-z]+(?:\\s*\\(\\s*\\d+\\s*(?:,\\s*\\d+\\s*)?\\))?(?:\\s+UNSIGNED)?"
			+ "(?:\\s+NOT\\s+NULL|\\s+NULL)?(?:\\s+DEFAULT\\s+" + LITERAL + ")?";

	private static final String ACTION = String.join("|", ADD_INDEX, "DROP\\s+(?:INDEX|KEY)\\s+" + NAME,
			"RENAME\\s+(?:INDEX|KEY)\\s+" + NAME + "\\s+TO\\s+" + NAME,
			"ALTER\\s+INDEX\\s+" + NAME + "\\s+(?:VISIBLE|INVISIBLE)", "DROP\\s+COLUMN\\s+" + NAME,
			"(?:ADD|MODIFY)\\s+COLUMN\\s+" + NAME + "\\s+" + COLUMN_TYPE);

	private static final List<Pattern> ALLOWED = List.of(CREATE_INDEX,
			DdlSyntax.compile("DROP\\s+INDEX\\s+" + NAME + "\\s+ON\\s+(" + NAME + ")"), DdlSyntax.alterTable(ACTION));

	static Optional<SchemaChange> parse(String input) {
		String ddl = input.strip().replaceFirst("\\s*;$", "");
		if (ddl.length() > MAX_LENGTH) {
			return Optional.empty();
		}
		return ALLOWED.stream()
			.map(pattern -> pattern.matcher(ddl))
			.filter(Matcher::matches)
			.findFirst()
			.map(matcher -> new SchemaChange(DdlSyntax.tableName(matcher.group(1)), ddl));
	}

}
