"""템플릿 12종 x 어휘 3벌 = 36개 + 홀드아웃 6종 x 3벌 = 18개 + 새 유형(fresh) 6종 x 3벌 = 18개 평가 사례를 결정적으로 생성한다 (난수 없음, 같은 입력이면 같은 결과).

사용: python -I ml/eval/gen_cases.py        -> ml/eval/cases_generated.json, cases_holdout.json, cases_fresh.json
few-shot 예시(fewshot.json)의 테이블(sessions, bookings, articles, payments, members, logs)은 쓰지 않는다.
학습 데이터(M7)를 만들 때는 별도 어휘로 만들어 평가 사례와 겹치지 않게 한다.
"""
import json
from pathlib import Path

VOCABS = [
    dict(t="invoices", fk="customer_id", ts="issued_at", num="amount", code="invoice_no", name="customer_name",
         cat="region_id", st="status", child="invoice_lines", cfk="invoice_id", func="DATE", rows=900000),
    dict(t="tickets", fk="assignee_id", ts="opened_at", num="points", code="ticket_no", name="subject",
         cat="queue_id", st="state", child="ticket_comments", cfk="ticket_id", func="YEAR", rows=600000),
    dict(t="shipments", fk="warehouse_id", ts="shipped_at", num="weight", code="tracking_no", name="carrier",
         cat="route_id", st="phase", child="shipment_items", cfk="shipment_id", func="DATE", rows=1200000),
]

HEADER = "id | select_type | table | type | possible_keys | key | rows | filtered | Extra"


def explain(*rows):
    lines = [HEADER] + [" | ".join(str(c) for c in r) for r in rows]
    return "\n".join(lines)


def schema(v, keys=(), child=False):
    cols = (f"  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  {v['fk']} BIGINT NOT NULL,\n  {v['st']} VARCHAR(20) NOT NULL,\n"
            f"  {v['num']} INT NOT NULL,\n  {v['code']} VARCHAR(20) NOT NULL,\n  {v['name']} VARCHAR(50) NOT NULL,\n"
            f"  {v['cat']} BIGINT NOT NULL,\n  {v['ts']} DATETIME NOT NULL")
    ks = "".join(f",\n  KEY {n} ({', '.join(c)})" for n, c in keys)
    text = f"CREATE TABLE {v['t']} (\n{cols}{ks}\n);"
    if child:
        text += (f"\nCREATE TABLE {v['child']} (\n  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  {v['cfk']} BIGINT NOT NULL,\n"
                 f"  qty INT NOT NULL\n);")
    return text


def case(kind, vi, v, **kw):
    return {"id": f"g-{kind}-v{vi + 1}", "kind": kind, **kw}


def t_missing_index(vi, v):
    q = f"SELECT id, {v['num']} FROM {v['t']} WHERE {v['fk']} = 1234"
    return case("missing-index", vi, v, title="WHERE 컬럼 인덱스 없음", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 1800, "10.00", "Using where")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["fk"]]]}])


def t_composite_sort(vi, v):
    q = f"SELECT id, {v['num']} FROM {v['t']} WHERE {v['fk']} = 77 AND {v['st']} = 'OPEN' ORDER BY {v['ts']} DESC LIMIT 20"
    return case("composite-sort", vi, v, title="등치 2개 + 정렬", schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])]),
                existing_indexes=[["id"], [v["fk"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 200, "10.00", "Using where; Using filesort")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [
                    [v["fk"], v["st"], v["ts"]], [v["st"], v["fk"], v["ts"]], [v["fk"], v["st"]]]}])


def t_wrong_order(vi, v):
    q = f"SELECT id, {v['num']} FROM {v['t']} WHERE {v['fk']} = 77 AND {v['ts']} >= '2026-01-01'"
    return case("wrong-order", vi, v, title="복합 인덱스 컬럼 순서 반대",
                schema=schema(v, [("idx_ts_fk", [v["ts"], v["fk"]])]), existing_indexes=[["id"], [v["ts"], v["fk"]]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "range", "idx_ts_fk", "idx_ts_fk", int(v["rows"] * 0.8), "10.00", "Using index condition")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["fk"], v["ts"]]]}])


def t_function(vi, v):
    f = v["func"]
    cond = f"{f}({v['ts']}) = '2026-03-01'" if f == "DATE" else f"{f}({v['ts']}) = 2026"
    q = f"SELECT id, {v['num']} FROM {v['t']} WHERE {cond}"
    return case("function-on-column", vi, v, title="인덱스 컬럼에 함수", schema=schema(v, [(f"idx_{v['ts']}", [v["ts"]])]),
                existing_indexes=[["id"], [v["ts"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 4000, "100.00", "Using where")),
                accept=[{"type": "REWRITE", "must_match": [f"{v['ts']}\\s*>=", f"{v['ts']}\\s*<"],
                         "must_not_match": [f"{f}\\s*\\(\\s*{v['ts']}"]}])


def t_implicit_cast(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} WHERE {v['code']} = 5550001234"
    return case("implicit-cast", vi, v, title="문자열 컬럼 vs 숫자", schema=schema(v, [(f"idx_{v['code']}", [v["code"]])]),
                existing_indexes=[["id"], [v["code"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", f"idx_{v['code']}", "NULL", v["rows"], "10.00", "Using where")),
                accept=[{"type": "REWRITE", "must_match": [f"{v['code']}\\s*=\\s*['\\\"]5550001234['\\\"]"]}])


def t_join(vi, v):
    q = f"SELECT c.id, c.qty FROM {v['t']} p JOIN {v['child']} c ON c.{v['cfk']} = p.id WHERE p.{v['fk']} = 55"
    return case("join-missing-index", vi, v, title="JOIN FK 인덱스 없음",
                schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])], child=True),
                existing_indexes=[[f"{v['t']}.id"], [f"{v['t']}.{v['fk']}"], [f"{v['child']}.id"]],
                row_counts={v["t"]: v["rows"], v["child"]: v["rows"] * 3}, query=q,
                explain=explain((1, "SIMPLE", "p", "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 12, "100.00", "Using index"),
                                (1, "SIMPLE", "c", "ALL", "NULL", "NULL", v["rows"] * 3 - 9000, "10.00", "Using where; Using join buffer (hash join)")),
                accept=[{"type": "INDEX", "table": v["child"], "starts_with_any": [[v["cfk"]]]}])


def t_sort_limit(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} WHERE {v['cat']} = 9 ORDER BY {v['num']} DESC LIMIT 20"
    return case("sort-limit", vi, v, title="WHERE + ORDER BY LIMIT", schema=schema(v, [(f"idx_{v['cat']}", [v["cat"]])]),
                existing_indexes=[["id"], [v["cat"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['cat']}", f"idx_{v['cat']}", 30000, "100.00", "Using filesort")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["cat"], v["num"]]]}])


def t_no_duplicate(vi, v):
    q = f"SELECT COUNT(*) FROM {v['t']} WHERE {v['st']} = 'DONE'"
    return case("no-duplicate-index", vi, v, title="이미 인덱스 + 저선택도", schema=schema(v, [(f"idx_{v['st']}", [v["st"]])]),
                existing_indexes=[["id"], [v["st"]]], row_counts={v["t"]: v["rows"] * 3}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['st']}", f"idx_{v['st']}", int(v["rows"] * 1.8), "100.00", "Using index")),
                accept=[{"type": "CACHE"}])


def t_covering(vi, v):
    q = f"SELECT SUM({v['num']}) FROM {v['t']} WHERE {v['fk']} = 8"
    return case("covering-index", vi, v, title="커버링 인덱스", schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])]),
                existing_indexes=[["id"], [v["fk"]]], row_counts={v["t"]: v["rows"] * 2}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 90000, "100.00", "NULL")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["fk"], v["num"]]]}])


def t_wildcard(vi, v):
    q = f"SELECT id, {v['code']} FROM {v['t']} WHERE {v['name']} LIKE '%son'"
    return case("leading-wildcard", vi, v, title="LIKE 앞쪽 와일드카드", schema=schema(v, [(f"idx_{v['name']}", [v["name"]])]),
                existing_indexes=[["id"], [v["name"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "index", "NULL", f"idx_{v['name']}", v["rows"] - 9000, "11.11", "Using where; Using index")),
                accept=[{"type": "CACHE"}])


def t_not_in(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} WHERE id NOT IN (SELECT {v['cfk']} FROM {v['child']})"
    return case("not-in-subquery", vi, v, title="NOT IN 서브쿼리", schema=schema(v, child=True),
                existing_indexes=[[f"{v['t']}.id"], [f"{v['child']}.id"]],
                row_counts={v["t"]: v["rows"], v["child"]: v["rows"] * 3}, query=q,
                explain=explain((1, "PRIMARY", v["t"], "ALL", "NULL", "NULL", v["rows"] - 1000, "100.00", "Using where"),
                                (2, "DEPENDENT SUBQUERY", v["child"], "ALL", "NULL", "NULL", v["rows"] * 3 - 5000, "10.00", "Using where")),
                accept=[{"type": "REWRITE", "must_match": ["NOT\\s+EXISTS|LEFT\\s+JOIN"], "must_not_match": ["NOT\\s+IN"]},
                        {"type": "INDEX", "table": v["child"], "starts_with_any": [[v["cfk"]]]}])


def t_deep_offset(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} ORDER BY id DESC LIMIT 20 OFFSET 900000"
    return case("deep-offset", vi, v, title="깊은 OFFSET", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"] * 2}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "index", "NULL", "PRIMARY", 900020, "100.00", "Backward index scan")),
                accept=[{"type": "REWRITE", "must_match": ["\\bid\\s*<"], "must_not_match": ["OFFSET"]}])


# ---- 홀드아웃: few-shot 예시에 없는 유형 (일반화 측정용, 예시를 만들 때 이 유형을 넣지 않는다) ----
def t_leftmost_prefix(vi, v):
    q = f"SELECT id, {v['num']} FROM {v['t']} WHERE {v['ts']} = '2026-03-01 10:00:00'"
    return case("h-leftmost-prefix", vi, v, title="복합 인덱스의 두 번째 컬럼만 조건에 사용",
                schema=schema(v, [("idx_fk_ts", [v["fk"], v["ts"]])]), existing_indexes=[["id"], [v["fk"], v["ts"]]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "index", "NULL", "idx_fk_ts", v["rows"] - 2000, "10.00", "Using where; Using index")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["ts"]]]}])


def t_group_by(vi, v):
    q = f"SELECT {v['cat']}, COUNT(*) FROM {v['t']} GROUP BY {v['cat']}"
    return case("h-group-by", vi, v, title="GROUP BY 인덱스 없음", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 3000, "100.00", "Using temporary")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["cat"]]]}])


def t_max(vi, v):
    q = f"SELECT MAX({v['ts']}) FROM {v['t']} WHERE {v['fk']} = 8"
    return case("h-max-per-key", vi, v, title="조건 + MAX", schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])]),
                existing_indexes=[["id"], [v["fk"]]], row_counts={v["t"]: v["rows"] * 2}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 70000, "100.00", "NULL")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["fk"], v["ts"]]]}])


def t_arithmetic(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} WHERE {v['num']} + 1 = 100"
    return case("h-arithmetic-on-column", vi, v, title="인덱스 컬럼에 산술 연산", schema=schema(v, [(f"idx_{v['num']}", [v["num"]])]),
                existing_indexes=[["id"], [v["num"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 5000, "100.00", "Using where")),
                accept=[{"type": "REWRITE", "must_match": [f"{v['num']}\\s*=\\s*99"], "must_not_match": [f"{v['num']}\\s*\\+"]}])


def t_count_all(vi, v):
    q = f"SELECT COUNT(*) FROM {v['t']}"
    return case("h-count-all", vi, v, title="전체 COUNT(*)", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"] * 4}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "index", "NULL", "PRIMARY", v["rows"] * 4 - 8000, "100.00", "Using index")),
                accept=[{"type": "CACHE"}])


def t_exists(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} p WHERE EXISTS (SELECT 1 FROM {v['child']} c WHERE c.{v['cfk']} = p.id)"
    return case("h-exists-missing-index", vi, v, title="EXISTS 서브쿼리 FK 인덱스 없음", schema=schema(v, child=True),
                existing_indexes=[[f"{v['t']}.id"], [f"{v['child']}.id"]],
                row_counts={v["t"]: v["rows"], v["child"]: v["rows"] * 3}, query=q,
                explain=explain((1, "PRIMARY", "p", "ALL", "NULL", "NULL", v["rows"] - 900, "100.00", "Using where"),
                                (2, "DEPENDENT SUBQUERY", "c", "ALL", "NULL", "NULL", v["rows"] * 3 - 7000, "10.00", "Using where")),
                accept=[{"type": "INDEX", "table": v["child"], "starts_with_any": [[v["cfk"]]]}])


HOLDOUT = [t_leftmost_prefix, t_group_by, t_max, t_arithmetic, t_count_all, t_exists]


# ---- 새 유형(fresh): few-shot·힌트·홀드아웃을 만들 때 보지 않은 유형. 첫 실행만 깨끗한 일반화 측정이다. ----
def t_sort_only(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} ORDER BY {v['ts']} DESC LIMIT 20"
    return case("n-sort-only-limit", vi, v, title="WHERE 없는 ORDER BY LIMIT", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 2000, "100.00", "Using filesort")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["ts"]]]}])


def t_trailing_wildcard(vi, v):
    q = f"SELECT id, {v['code']} FROM {v['t']} WHERE {v['name']} LIKE 'son%'"
    return case("n-trailing-wildcard", vi, v, title="LIKE 뒤쪽 와일드카드, 인덱스 없음", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 1500, "11.11", "Using where")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["name"]]]}])


def t_scalar_subquery(vi, v):
    q = (f"SELECT p.id, (SELECT COUNT(*) FROM {v['child']} c WHERE c.{v['cfk']} = p.id) AS n "
         f"FROM {v['t']} p WHERE p.{v['fk']} = 55")
    return case("n-scalar-subquery", vi, v, title="SELECT 목록의 상관 서브쿼리", schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])], child=True),
                existing_indexes=[[f"{v['t']}.id"], [f"{v['t']}.{v['fk']}"], [f"{v['child']}.id"]],
                row_counts={v["t"]: v["rows"], v["child"]: v["rows"] * 3}, query=q,
                explain=explain((1, "PRIMARY", "p", "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 12, "100.00", "NULL"),
                                (2, "DEPENDENT SUBQUERY", "c", "ALL", "NULL", "NULL", v["rows"] * 3 - 9000, "100.00", "NULL")),
                accept=[{"type": "INDEX", "table": v["child"], "starts_with_any": [[v["cfk"]]]}])


def t_eq_range_extend(vi, v):
    q = f"SELECT id, {v['name']} FROM {v['t']} WHERE {v['fk']} = 12 AND {v['num']} BETWEEN 100 AND 200"
    return case("n-eq-range-extend", vi, v, title="등치 + 범위, 단일 인덱스만 있음", schema=schema(v, [(f"idx_{v['fk']}", [v["fk"]])]),
                existing_indexes=[["id"], [v["fk"]]], row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ref", f"idx_{v['fk']}", f"idx_{v['fk']}", 40000, "11.11", "Using index condition; Using where")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["fk"], v["num"]]]}])


def t_min_by_group(vi, v):
    q = f"SELECT {v['cat']}, MIN({v['num']}) FROM {v['t']} GROUP BY {v['cat']}"
    return case("n-min-by-group", vi, v, title="그룹별 MIN, 인덱스 없음", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 3000, "100.00", "Using temporary")),
                accept=[{"type": "INDEX", "table": v["t"], "starts_with_any": [[v["cat"], v["num"]], [v["cat"]]]}])


def t_having_to_where(vi, v):
    q = f"SELECT {v['cat']}, COUNT(*) FROM {v['t']} GROUP BY {v['cat']} HAVING {v['cat']} = 5"
    return case("n-having-to-where", vi, v, title="HAVING의 그룹 컬럼 조건", schema=schema(v), existing_indexes=[["id"]],
                row_counts={v["t"]: v["rows"]}, query=q,
                explain=explain((1, "SIMPLE", v["t"], "ALL", "NULL", "NULL", v["rows"] - 3000, "100.00", "Using temporary")),
                accept=[{"type": "REWRITE", "must_match": [f"WHERE\\s+{v['cat']}\\s*=\\s*5"], "must_not_match": ["HAVING"]},
                        {"type": "INDEX", "table": v["t"], "starts_with_any": [[v["cat"]]]}])


FRESH = [t_sort_only, t_trailing_wildcard, t_scalar_subquery, t_eq_range_extend, t_min_by_group, t_having_to_where]


TEMPLATES = [t_missing_index, t_composite_sort, t_wrong_order, t_function, t_implicit_cast, t_join,
             t_sort_limit, t_no_duplicate, t_covering, t_wildcard, t_not_in, t_deep_offset]


def main():
    cases = [tpl(vi, v) for tpl in TEMPLATES for vi, v in enumerate(VOCABS)]
    out = Path(__file__).with_name("cases_generated.json")
    out.write_text(json.dumps(cases, ensure_ascii=False, indent=2), encoding="utf-8")
    holdout = [tpl(vi, v) for tpl in HOLDOUT for vi, v in enumerate(VOCABS)]
    out2 = Path(__file__).with_name("cases_holdout.json")
    out2.write_text(json.dumps(holdout, ensure_ascii=False, indent=2), encoding="utf-8")
    fresh = [tpl(vi, v) for tpl in FRESH for vi, v in enumerate(VOCABS)]
    out3 = Path(__file__).with_name("cases_fresh.json")
    out3.write_text(json.dumps(fresh, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"{len(cases)}개 -> {out}, {len(holdout)}개 -> {out2}, {len(fresh)}개 -> {out3}")


if __name__ == "__main__":
    main()
