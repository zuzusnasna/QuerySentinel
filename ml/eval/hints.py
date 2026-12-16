"""EXPLAIN과 쿼리 문자열에서 규칙으로 읽을 수 있는 진단 힌트를 만든다 (정답을 직접 알려주지 않는다).

백엔드 `PromptBuilder`로 옮길 때의 명세 역할도 한다. 힌트는 "가능한 원인" 수준이고, 모델이 EXPLAIN으로 확인하게 한다.
"""
import re

CACHE_RATIO = 0.25  # 기존 인덱스로 테이블의 이 비율 이상을 읽으면 인덱스를 더 만들어도 소용없다고 본다
BIG_OFFSET = 10000
FUNC = re.compile(r"\b(?:DATE|YEAR|MONTH|DAY|LOWER|UPPER)\s*\(\s*\w+\s*\)\s*(?:=|<|>|BETWEEN)", re.I)
ARITH = re.compile(r"\b\w+\s*[+\-*/]\s*\d+\s*(?:=|<|>)")
NUM_EQ = re.compile(r"\b(\w+)\s*=\s*(\d+)\b(?!['\"])")
WILDCARD = re.compile(r"LIKE\s+'%", re.I)
AGG = re.compile(r"\b(?:SUM|MAX|MIN|AVG)\(\s*\w+\s*\)", re.I)
EQ_COL = re.compile(r"\b(\w+)\s*=\s*(?:\d+|'[^']*')")
RANGE_COL = re.compile(r"\b(\w+)\s*(?:>=|<=|>|<)\s*(?:\d+|'[^']*')|\b(\w+)\s+BETWEEN\b", re.I)


def has_range_first_index(case):
    """기존 복합 인덱스의 앞 컬럼이 범위 조건이고 뒤 컬럼이 같은 쿼리의 등치 조건이면 True (컬럼 순서가 거꾸로)."""
    q = case["query"]
    eq = set(EQ_COL.findall(q))
    rng = {a or b for a, b in RANGE_COL.findall(q)}
    for idx in case["existing_indexes"]:
        cols = [c.split(".")[-1] for c in idx]
        if len(cols) >= 2 and cols[0] in rng and any(c in eq for c in cols[1:]):
            return True
    return False


def parse_explain(text):
    lines = [ln for ln in text.splitlines() if ln.strip()]
    keys = [k.strip() for k in lines[0].split("|")]
    return [dict(zip(keys, (c.strip() for c in ln.split("|")))) for ln in lines[1:]]


def diagnose(case):
    q, hints = case["query"], []
    string_cols = set(re.findall(r"^\s*(\w+)\s+(?:VARCHAR|CHAR)\b", case["schema"], re.I | re.M))
    wildcard = bool(WILDCARD.search(q))

    if FUNC.search(q):
        hints.append("A function wraps a column in WHERE, so an index on that column cannot be used. Rewrite the condition as a range on the bare column.")
    if ARITH.search(q):
        hints.append("Arithmetic on a column in WHERE prevents index use. Move the arithmetic to the constant side.")
    for col, num in NUM_EQ.findall(q):
        if col in string_cols:
            hints.append(f"Column {col} is a string type but is compared with the number {num} (implicit cast). Quote the literal; do not add an index.")
    if wildcard:
        hints.append("LIKE with a leading % cannot use a B-tree index, and any prefix rewrite changes the result. No index or rewrite fixes it; recommend caching.")
    m = re.search(r"OFFSET\s+(\d+)", q, re.I)
    if m and int(m.group(1)) >= BIG_OFFSET:
        hints.append("A large OFFSET reads and discards all skipped rows even with an index. Use keyset pagination (WHERE id < last_seen_id) instead of a new index.")

    counts = case["row_counts"]
    for r in parse_explain(case["explain"]):
        tbl, typ, pk, key = r.get("table", ""), r.get("type", ""), r.get("possible_keys", ""), r.get("key", "")
        extra, sel = r.get("Extra", ""), r.get("select_type", "")
        if typ == "ALL" and pk == "NULL" and key == "NULL":
            hints.append(f"{tbl}: full table scan and no candidate index.")
        if typ == "ALL" and pk not in ("NULL", "") and key == "NULL":
            hints.append(f"{tbl}: candidate index {pk} exists but is not used. Look for a function, arithmetic or type mismatch on the indexed column.")
        if "DEPENDENT SUBQUERY" in sel:
            if re.search(r"\bNOT\s+IN\b", q, re.I):
                hints.append(f"The subquery on {tbl} runs once per outer row with a full scan. Add an index on its correlation column (the column joined to the outer table); a NOT IN subquery can alternatively be rewritten as NOT EXISTS / LEFT JOIN.")
            else:
                hints.append(f"The subquery on {tbl} runs once per outer row with a full scan because its correlation column (the column joined to the outer table) has no index. Rewriting EXISTS / IN / JOIN does not remove the scan; add an index on that column of {tbl}.")
        if "filesort" in extra:
            hints.append("filesort: a composite index (equality columns first, then the sort column) removes the sort.")
        if "temporary" in extra:
            hints.append("Temporary table: an index on the grouping column avoids it.")
        if typ == "index" and "Using where" in extra and key not in ("NULL", "") and not wildcard:
            hints.append(f"Full scan of index {key} with a WHERE filter: the filtered column is not the leading column of that index. The filtered column needs its own index starting with it.")
        total = counts.get(tbl)
        if typ in ("ref", "range") and key not in ("NULL", "") and total:
            ratio = int(r["rows"]) / total
            if ratio >= CACHE_RATIO and "filesort" not in extra and has_range_first_index(case):
                hints.append(f"Index {key} reads about {ratio:.0%} of {tbl} because its leading column is a range condition while an equality-condition column comes after it. Put the equality columns before the range column in a new composite index.")
            elif ratio >= CACHE_RATIO and "filesort" not in extra:
                hints.append(f"Index {key} already reads about {ratio:.0%} of {tbl}. Another index cannot reduce that much; recommend caching.")
            elif AGG.search(q) and "Using index" not in extra:
                hints.append(f"Index {key} is used but every matching row is still fetched from the table (Extra lacks 'Using index'). A composite index that also includes the aggregated column makes it index-only.")
    return list(dict.fromkeys(hints))
