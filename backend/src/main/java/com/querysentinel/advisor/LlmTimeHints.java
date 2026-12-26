package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.OrderByElement;

/** 시각을 숫자로 바꿔 비교하거나 정렬하는 식을, 컬럼이 그대로 드러나는 같은 뜻의 식으로 바꾼다. */
final class LlmTimeHints {

	private static final Set<String> TIMES = Set.of("date", "datetime", "timestamp");

	/** 값이 커지면 결과도 커지거나 같은 함수. 같아질 수 있으므로 원래 컬럼이 다음 정렬 기준일 때만 뺄 수 있다. */
	private static final Set<String> ROUNDED = Set.of("DATE", "YEAR", "TO_DAYS", "TO_SECONDS", "LAST_DAY");

	private LlmTimeHints() {
	}

	/** 컬럼 순서 그대로인 계산 값으로 정렬하고 그 순서의 인덱스가 이미 있으면, 컬럼으로 정렬하라고 알려 준다. */
	static String sameOrder(List<OrderByElement> elements, Map<String, TableInfo> schema, List<TableUsage> usages) {
		List<String> order = new ArrayList<>();
		String index = null;
		for (int i = 0; elements != null && i < elements.size(); i++) {
			OrderByElement element = elements.get(i);
			if (element.getExpression() instanceof Column || !QueryShapeAnalyzer.containsColumn(element.getExpression())) {
				order.add(element.toString());
				continue;
			}
			Column column = sorted(element.getExpression());
			TableUsage usage = column == null ? null : usage(column, schema, usages);
			if (usage == null) {
				return null;
			}
			String name = QueryShapeAnalyzer.clean(column.getColumnName());
			OrderByElement next = i + 1 < elements.size() ? elements.get(i + 1) : null;
			String type = schema.get(usage.table).columns().get(name);
			boolean repeated = next != null && next.getExpression().toString().equals(column.toString());
			if (!isExact(element.getExpression(), type) && !(repeated && next.isAsc() == element.isAsc() && TIMES.contains(type))) {
				return null;
			}
			if (order.isEmpty()) {
				index = orderedIndex(schema.get(usage.table), usage, name);
			}
			order.add(column + (element.isAsc() ? "" : " DESC"));
			i += repeated ? 1 : 0;
		}
		return index == null ? null
				: "ORDER BY sorts by a value calculated from a column, but that value keeps the order of the column, and index %s already has that order. REWRITE: replace the whole ORDER BY clause with ORDER BY %s and keep everything else unchanged."
					.formatted(index, String.join(", ", order));
	}

	/** 컬럼 하나를 순서가 바뀌지 않게 계산한 식이면 그 컬럼 */
	private static Column sorted(Expression expression) {
		Expression inner = switch (expression) {
			case Function function when function.getParameters() != null && function.getParameters().size() == 1
					&& (ROUNDED.contains(function.getName().toUpperCase(Locale.ROOT)) || "UNIX_TIMESTAMP".equalsIgnoreCase(function.getName())) ->
				function.getParameters().get(0);
			case Addition add when !QueryShapeAnalyzer.containsColumn(add.getRightExpression()) -> add.getLeftExpression();
			case Subtraction subtract when !QueryShapeAnalyzer.containsColumn(subtract.getRightExpression()) -> subtract.getLeftExpression();
			default -> null;
		};
		return inner instanceof Column column ? column : null;
	}

	/** 값이 다르면 결과도 반드시 다른 식. 문자열에 숫자를 더하면 순서가 바뀐다. */
	private static boolean isExact(Expression expression, String type) {
		return !(expression instanceof Function function) ? QueryShapeAnalyzer.NUMBERS.contains(type)
				: "UNIX_TIMESTAMP".equalsIgnoreCase(function.getName()) && TIMES.contains(type) || "DATE".equalsIgnoreCase(function.getName()) && "date".equals(type);
	}

	private static TableUsage usage(Column column, Map<String, TableInfo> schema, List<TableUsage> usages) {
		String qualifier = column.getTable() == null || column.getTable().getName() == null ? null : QueryShapeAnalyzer.clean(column.getTable().getName());
		return usages.stream().filter(usage -> qualifier == null || usage.alias.equals(qualifier))
			.filter(usage -> schema.get(usage.table).columns().containsKey(QueryShapeAnalyzer.clean(column.getColumnName()))).findFirst().orElse(null);
	}

	/** 등치 조건 뒤에 이 컬럼이 와서 이미 정렬돼 있는 인덱스의 이름 */
	private static String orderedIndex(TableInfo table, TableUsage usage, String column) {
		return table.indexes().stream().filter(index -> {
			int position = index.columns().stream().map(each -> each.replace(" DESC", "")).toList().indexOf(column);
			return position >= 0 && usage.equality.containsAll(index.columns().subList(0, position));
		}).map(index -> index.name()).findFirst().orElse(null);
	}

}
