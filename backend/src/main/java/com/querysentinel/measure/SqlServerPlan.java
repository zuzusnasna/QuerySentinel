package com.querysentinel.measure;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * {@code SET STATISTICS XML ON}이 돌려주는 실제 실행 계획. 규칙과 화면이 함께 쓰도록 MySQL의 실행 계획과 같은 이름으로 바꾼다.
 * @param tree 화면에 근거로 보일 연산 목록
 */
record SqlServerPlan(long rowsExamined, List<PlanRow> rows, String tree) {

	private static final Set<String> READS = Set.of("Table Scan", "Clustered Index Scan", "Clustered Index Seek", "Index Scan",
			"Index Seek", "Key Lookup", "RID Lookup");

	static SqlServerPlan parse(String xml, Map<String, IndexInfo> indexes, Set<String> primaryNames) {
		Reader reader = new Reader(indexes, primaryNames);
		reader.visit(document(xml), 0);
		return new SqlServerPlan(Math.round(reader.examined), reader.finish(), reader.tree.toString().stripTrailing());
	}

	private static Element document(String xml) {
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
		}
		catch (ParserConfigurationException | SAXException | IOException e) {
			throw new IllegalStateException("SQL Server의 실행 계획을 읽지 못했습니다.", e);
		}
	}

	private static List<Element> children(Element parent) {
		List<Element> children = new ArrayList<>();
		for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node instanceof Element element) {
				children.add(element);
			}
		}
		return children;
	}

	private static double number(Element element, String attribute) {
		String value = element.getAttribute(attribute);
		return value.isEmpty() ? 0 : Double.parseDouble(value);
	}

	private static String unquote(String name) {
		return name.replace("[", "").replace("]", "");
	}

	private static final class Reader {

		private final Map<String, IndexInfo> indexes;

		private final Set<String> primaryNames;

		private final List<PlanRow> rows = new ArrayList<>();

		private final StringBuilder tree = new StringBuilder();

		private double examined;

		private boolean sorts;

		private boolean spools;

		private boolean lookups;

		Reader(Map<String, IndexInfo> indexes, Set<String> primaryNames) {
			this.indexes = indexes;
			this.primaryNames = primaryNames;
		}

		void visit(Element element, int depth) {
			boolean operator = element.getTagName().equals("RelOp");
			if (operator) {
				read(element, depth);
			}
			children(element).forEach(child -> visit(child, operator ? depth + 1 : depth));
		}

		private void read(Element operator, int depth) {
			String physical = operator.getAttribute("PhysicalOp");
			String logical = operator.getAttribute("LogicalOp");
			sorts |= physical.equals("Sort");
			spools |= physical.contains("Spool") || physical.equals("Hash Match") && logical.equals("Aggregate");

			double returned = 0;
			double read = 0;
			Element object = null;
			Element scan = null;
			for (Element child : children(operator)) {
				if (child.getTagName().equals("RunTimeInformation")) {
					for (Element thread : children(child)) {
						returned += number(thread, "ActualRows");
						read += number(thread, thread.hasAttribute("ActualRowsRead") ? "ActualRowsRead" : "ActualRows");
					}
				}
				for (Element inner : children(child)) {
					if (inner.getTagName().equals("Object")) {
						object = inner;
						scan = child;
					}
				}
			}
			tree.append("  ".repeat(depth)).append(physical);
			if (object != null) {
				tree.append(' ').append(unquote(object.getAttribute("Table")));
				if (object.hasAttribute("Index")) {
					tree.append('.').append(unquote(object.getAttribute("Index")));
				}
			}
			tree.append(String.format(Locale.ROOT, " (실제 %,.0f행%s)", returned,
					object != null && READS.contains(physical) ? String.format(Locale.ROOT, ", 읽은 %,.0f행", read) : ""))
				.append('\n');
			if (object == null || !READS.contains(physical)) {
				return;
			}
			examined += read;
			if (scan.getAttribute("Lookup").matches("1|true") || physical.endsWith("Lookup")) {
				lookups = true;
				return;
			}
			String table = unquote(object.getAttribute("Table"));
			String index = unquote(object.getAttribute("Index"));
			String key = index.isEmpty() ? null : primaryNames.contains(index) ? "PRIMARY" : index;
			List<String> extra = new ArrayList<>();
			if (scan.getElementsByTagName("Predicate").getLength() > 0) {
				extra.add("Using where");
			}
			String alias = unquote(object.getAttribute("Alias"));
			rows.add(new PlanRow("SIMPLE", alias.isEmpty() ? table : alias, access(physical, scan, key), null,
					physical.equals("Clustered Index Scan") ? null : key, Math.round(number(operator, "EstimateRows")),
					read == 0 ? null : Math.round(returned / read * 10_000) / 100.0,
					extra.isEmpty() ? null : String.join("; ", extra)));
		}

		private String access(String physical, Element scan, String key) {
			if (!physical.endsWith("Seek")) {
				return physical.equals("Index Scan") ? "index" : "ALL";
			}
			if (scan.getElementsByTagName("StartRange").getLength() + scan.getElementsByTagName("EndRange").getLength() > 0) {
				return "range";
			}
			IndexInfo index = indexes.get(key);
			Element prefix = (Element) scan.getElementsByTagName("Prefix").item(0);
			boolean oneRow = index != null && index.unique() && prefix != null
					&& prefix.getElementsByTagName("RangeColumns").item(0).getChildNodes().getLength() >= index.columns().size();
			return oneRow ? "const" : "ref";
		}

		/** MySQL처럼 정렬과 묶기는 가장 먼저 읽는 테이블에 적는다. */
		List<PlanRow> finish() {
			if (!rows.isEmpty()) {
				PlanRow first = rows.getFirst();
				List<String> extra = new ArrayList<>();
				if (first.extra() != null) {
					extra.add(first.extra());
				}
				if (spools) {
					extra.add("Using temporary");
				}
				if (sorts) {
					extra.add("Using filesort");
				}
				if (!lookups && rows.size() == 1 && first.key() != null && !first.key().equals("PRIMARY")) {
					extra.add("Using index");
				}
				rows.set(0, new PlanRow(first.selectType(), first.table(), first.accessType(), null, first.key(), first.rows(),
						first.filtered(), extra.isEmpty() ? null : String.join("; ", extra)));
			}
			return List.copyOf(rows);
		}

	}

}
