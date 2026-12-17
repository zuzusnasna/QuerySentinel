"""학습용 합성 데이터(JSONL) 생성기. 평가 세트와 겹치지 않게 만든다 (난수 없음, 같은 입력이면 같은 결과).

사용: python -I ml/train/gen_train.py [--variants 15] [--out ml/train/data/train.jsonl]

- 유형 20종 x 어휘 8벌 x 변형 N. 평가 유형 24종(기존 12 + 홀드아웃 6 + fresh 6)은 쓰지 않는다.
- 어휘(테이블·컬럼)도 평가·few-shot과 겹치지 않는다. 겹침은 test_gen_train.py가 막는다.
- 한 줄 = 평가와 같은 시스템/사용자 프롬프트(힌트 포함) + 정답 응답. 정답은 평가 판정기와 안전장치를 통과해야 한다.
- 정답은 규칙으로 만든 것이라 샌드박스(M5) 검증을 거치지 않았다. 학습에 쓰기 전에 샌드박스로 걸러야 한다.
"""
import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE.parent / "eval"))
import gen_cases as G  # noqa: E402
import run_eval as E  # noqa: E402

VOCABS = [
    dict(t="employees", fk="manager_id", ts="hired_at", num="salary", code="emp_no", name="full_name", cat="team_id",
         st="status", child="timesheets", cfk="employee_id", dim="departments", rows=250000),
    dict(t="vehicles", fk="owner_id", ts="registered_at", num="mileage", code="plate_no", name="model_name", cat="branch_id",
         st="condition_state", child="inspections", cfk="vehicle_id", dim="branches", rows=480000),
    dict(t="subscriptions", fk="account_id", ts="renewed_at", num="price", code="sub_code", name="plan_name", cat="plan_id",
         st="sub_state", child="sub_events", cfk="subscription_id", dim="plans", rows=700000),
    dict(t="appointments", fk="patient_id", ts="scheduled_at", num="duration", code="appt_no", name="doctor_name", cat="clinic_id",
         st="appt_status", child="appt_notes", cfk="appointment_id", dim="clinics", rows=320000),
    dict(t="deliveries", fk="courier_id", ts="delivered_at", num="distance", code="parcel_no", name="receiver", cat="hub_id",
         st="delivery_state", child="delivery_scans", cfk="delivery_id", dim="hubs", rows=1500000),
    dict(t="enrollments", fk="student_id", ts="enrolled_at", num="credits", code="enroll_no", name="course_title", cat="course_id",
         st="enroll_state", child="enroll_grades", cfk="enrollment_id", dim="courses", rows=410000),
    dict(t="listings", fk="seller_id", ts="listed_at", num="asking_price", code="sku", name="headline", cat="category_id",
         st="listing_state", child="listing_photos", cfk="listing_id", dim="categories", rows=900000),
    dict(t="transfers", fk="sender_id", ts="sent_at", num="fee", code="ref_no", name="memo", cat="bank_id",
         st="transfer_state", child="transfer_logs", cfk="transfer_id", dim="banks", rows=1100000),
]
PREFIXES = ["ar", "bo", "ce", "di", "el", "fa", "gu", "ho"]
STATES = ["OPEN", "DONE", "HOLD", "NEW", "LATE"]
SCALES = [1, 2, 3, 5]


class C(dict):
    """어휘 + 변형 값. c.t 처럼 속성으로 읽는다."""
    __getattr__ = dict.__getitem__


def ctx(vi, v, k):
    month = 1 + k % 12
    return C(v, rows=v["rows"] * SCALES[k % 4], n=10 + 7 * k + 3 * vi, d=f"2026-{month:02d}-01", d2=f"2026-{month:02d}-03",
             pre=PREFIXES[(k + vi) % len(PREFIXES)], s=STATES[(k + vi) % len(STATES)], k=k)


def scanned(c):
    return c.rows - c.rows // 200


def full(c, filt="10.00", extra="Using where", pk="NULL"):
    return (1, "SIMPLE", c.t, "ALL", pk, "NULL", scanned(c), filt, extra)


def ev_full(c):
    return f"type=ALL, key=NULL, rows={scanned(c)}"


def answer(type_, statement, why, gain, evidence):
    return {"type": type_, "statement": statement, "rationale": why, "expected_improvement": gain, "evidence": evidence}


def index_answer(c, cols, why, ddl_cols=None):
    ddl = ", ".join(ddl_cols or cols)
    return answer("INDEX", f"CREATE INDEX idx_{c.t}_{'_'.join(cols)} ON {c.t} ({ddl})", why,
                  f"조회 행이 약 {scanned(c):,}건에서 크게 줄 것으로 예상됩니다.", ev_full(c))


def accept_index(c, *orders):
    return [{"type": "INDEX", "table": c.t, "starts_with_any": [list(o) for o in orders]}]


def case(c, kind, title, sch, query, expl, accept, ans, idxs=None, counts=None):
    return {"kind": kind, "title": title, "schema": sch, "existing_indexes": idxs or [["id"]],
            "row_counts": counts or {c.t: c.rows}, "query": query, "explain": G.explain(*expl),
            "accept": accept, "answer": ans}


def k_three_col(c):
    q = f"SELECT id, {c.num} FROM {c.t} WHERE {c.cat} = {c.n} AND {c.st} = '{c.s}' AND {c.ts} >= '{c.d}'"
    why = f"등치 조건 {c.cat}, {c.st}를 앞에, 범위 조건 {c.ts}를 뒤에 둔 복합 인덱스가 필요합니다."
    return case(c, "three-col-composite", "등치 2개 + 범위", G.schema(c), q, [full(c, "1.11")],
                accept_index(c, [c.cat, c.st, c.ts], [c.st, c.cat, c.ts]), index_answer(c, [c.cat, c.st, c.ts], why))


def k_distinct(c):
    q = f"SELECT DISTINCT {c.cat} FROM {c.t}"
    return case(c, "distinct-col", "DISTINCT 컬럼에 인덱스 없음", G.schema(c), q, [full(c, "100.00", "Using temporary")],
                accept_index(c, [c.cat]), index_answer(c, [c.cat], f"{c.cat}로 중복을 제거하는데 인덱스가 없어 임시 테이블을 씁니다."))


def k_order_two(c):
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.fk} = {c.n} ORDER BY {c.st}, {c.ts} LIMIT 50"
    why = f"{c.fk} 등치 뒤에 정렬 컬럼 {c.st}, {c.ts}를 이어 두면 filesort를 없앨 수 있습니다."
    return case(c, "order-two-cols", "등치 + 정렬 컬럼 2개", G.schema(c), q, [full(c, "10.00", "Using where; Using filesort")],
                accept_index(c, [c.fk, c.st, c.ts]), index_answer(c, [c.fk, c.st, c.ts], why))


def k_narrow_range(c):
    q = f"SELECT id, {c.num} FROM {c.t} WHERE {c.ts} BETWEEN '{c.d}' AND '{c.d2}'"
    return case(c, "narrow-range", "좁은 기간 범위 조회", G.schema(c), q, [full(c, "0.50")],
                accept_index(c, [c.ts]), index_answer(c, [c.ts], f"좁은 {c.ts} 범위만 읽으면 되는데 인덱스가 없어 전체를 스캔합니다."))


def k_max_global(c):
    q = f"SELECT MAX({c.ts}) FROM {c.t}"
    return case(c, "max-ts-global", "전체 MAX", G.schema(c), q, [full(c, "100.00", "NULL")],
                accept_index(c, [c.ts]), index_answer(c, [c.ts], f"{c.ts}에 인덱스가 있으면 끝값 한 건만 읽어 MAX를 구할 수 있습니다."))


def k_eq_pair(c):
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.fk} = {c.n} AND {c.cat} = {c.n + 1}"
    return case(c, "eq-pair", "등치 2개, 인덱스 없음", G.schema(c), q, [full(c, "1.00")], accept_index(c, [c.fk, c.cat], [c.cat, c.fk]),
                index_answer(c, [c.fk, c.cat], f"{c.fk}와 {c.cat}를 함께 거는 복합 인덱스가 없어 전체를 스캔합니다."))


def k_group_two(c):
    q = f"SELECT {c.cat}, {c.st}, COUNT(*) FROM {c.t} GROUP BY {c.cat}, {c.st}"
    return case(c, "group-by-two", "GROUP BY 컬럼 2개", G.schema(c), q, [full(c, "100.00", "Using temporary")],
                accept_index(c, [c.cat, c.st]), index_answer(c, [c.cat, c.st], f"그룹 컬럼 {c.cat}, {c.st} 순서의 인덱스가 있으면 임시 테이블 없이 집계합니다."))


def k_like_prefix_eq(c):
    q = f"SELECT id, {c.code} FROM {c.t} WHERE {c.fk} = {c.n} AND {c.name} LIKE '{c.pre}%'"
    return case(c, "like-prefix-eq", "등치 + 앞부분 일치 LIKE", G.schema(c), q, [full(c, "1.11")],
                accept_index(c, [c.fk, c.name], [c.fk]), index_answer(c, [c.fk, c.name], f"등치 {c.fk} 뒤에 앞부분 일치 {c.name}를 두면 범위로 좁힐 수 있습니다."))


def k_string_lookup(c):
    q = f"SELECT id, {c.num} FROM {c.t} WHERE {c.code} = 'K{c.n:04d}'"
    return case(c, "string-lookup", "문자열 코드 조회", G.schema(c), q, [full(c, "10.00")],
                accept_index(c, [c.code]), index_answer(c, [c.code], f"{c.code}로 한 건을 찾는데 인덱스가 없어 전체를 스캔합니다."))


def k_concat(c):
    lit = f"K{c.n:04d}"
    q = f"SELECT id, {c.num} FROM {c.t} WHERE CONCAT({c.name}, '-', {c.code}) = '{c.pre}-{lit}'"
    key = f"idx_{c.name}_{c.code}"
    ans = answer("REWRITE", f"SELECT id, {c.num} FROM {c.t} WHERE {c.name} = '{c.pre}' AND {c.code} = '{lit}'",
                 f"CONCAT으로 컬럼을 가공해 {key}를 쓰지 못하니 각 컬럼을 직접 비교해야 합니다.",
                 "인덱스를 써서 읽는 행이 수십 건 수준으로 줄 것으로 예상됩니다.", f"type=ALL, possible_keys={key}, key=NULL")
    accept = [{"type": "REWRITE", "must_match": [f"{c.name}\\s*=\\s*'{c.pre}'", f"{c.code}\\s*=\\s*'{lit}'"], "must_not_match": ["CONCAT"]}]
    return case(c, "concat-rewrite", "CONCAT으로 컬럼 가공", G.schema(c, [(key, [c.name, c.code])]), q,
                [full(c, "100.00", pk=key)], accept, ans, idxs=[["id"], [c.name, c.code]])


def k_interval(c):
    q = f"SELECT id, {c.num} FROM {c.t} WHERE {c.ts} + INTERVAL 7 DAY > NOW()"
    key = f"idx_{c.ts}"
    ans = answer("REWRITE", f"SELECT id, {c.num} FROM {c.t} WHERE {c.ts} > NOW() - INTERVAL 7 DAY",
                 f"{c.ts}에 연산을 하면 {key}를 못 쓰니 계산을 상수 쪽으로 옮겨야 합니다.",
                 "인덱스 범위 스캔으로 바뀌어 읽는 행이 크게 줄 것으로 예상됩니다.", f"type=ALL, possible_keys={key}, key=NULL")
    accept = [{"type": "REWRITE", "must_match": [f"\\b{c.ts}\\s*>\\s*(?:NOW\\(\\)|CURRENT_TIMESTAMP)\\s*-\\s*INTERVAL\\s+7\\s+DAY"],
               "must_not_match": [f"{c.ts}\\s*\\+"]}]
    return case(c, "interval-on-column", "컬럼에 INTERVAL 연산", G.schema(c, [(key, [c.ts])]), q,
                [full(c, "33.33", pk=key)], accept, ans, idxs=[["id"], [c.ts]])


def k_low_card_group(c):
    key = f"idx_{c.st}"
    q = f"SELECT {c.st}, COUNT(*) FROM {c.t} GROUP BY {c.st}"
    ans = answer("CACHE", None, f"이미 {key}로 전체를 훑는 집계라 인덱스를 더 만들어도 줄일 수 없습니다.",
                 "결과를 캐시해 반복 집계 비용을 줄이는 것이 효과적입니다.", f"type=index, key={key}, rows={c.rows}, Extra=Using index")
    return case(c, "low-card-group", "저선택도 전체 집계", G.schema(c, [(key, [c.st])]), q,
                [(1, "SIMPLE", c.t, "index", key, key, c.rows, "100.00", "Using index")], [{"type": "CACHE"}], ans, idxs=[["id"], [c.st]])


def k_not_equal(c):
    key, rows = f"idx_{c.st}", int(c.rows * 0.9)
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.st} <> 'DONE'"
    ans = answer("CACHE", None, f"조건에 맞는 행이 대부분이라 {key}가 있어도 새 인덱스로 줄일 수 없습니다.",
                 "결과를 캐시해 반복 조회 비용을 줄이는 것이 효과적입니다.", f"type=range, key={key}, rows={rows}")
    return case(c, "not-equal-majority", "대부분이 조건에 맞는 부등 조회", G.schema(c, [(key, [c.st])]), q,
                [(1, "SIMPLE", c.t, "range", key, key, rows, "100.00", "Using index condition")], [{"type": "CACHE"}], ans, idxs=[["id"], [c.st]])


def k_wide_range(c):
    key, rows = f"idx_{c.ts}", int(c.rows * 0.85)
    q = f"SELECT id, {c.num} FROM {c.t} WHERE {c.ts} >= '2019-01-01'"
    ans = answer("CACHE", None, f"{key}로도 전체의 대부분을 읽는 넓은 범위라 인덱스를 더 만들어도 소용없습니다.",
                 "결과를 캐시해 반복 조회 비용을 줄이는 것이 효과적입니다.", f"type=range, key={key}, rows={rows}")
    return case(c, "wide-range", "넓은 기간 범위", G.schema(c, [(key, [c.ts])]), q,
                [(1, "SIMPLE", c.t, "range", key, key, rows, "100.00", "Using index condition")], [{"type": "CACHE"}], ans, idxs=[["id"], [c.ts]])


def k_in_list(c):
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.fk} IN ({c.n}, {c.n + 1}, {c.n + 2}, {c.n + 3}) AND {c.st} = '{c.s}'"
    return case(c, "in-list-multi", "IN 목록 + 등치", G.schema(c), q, [full(c, "1.00")], accept_index(c, [c.fk, c.st], [c.st, c.fk]),
                index_answer(c, [c.fk, c.st], f"{c.fk} 목록과 {c.st} 등치 조건을 함께 받는 복합 인덱스가 없습니다."))


def k_join_parent(c):
    q = f"SELECT p.id, d.label FROM {c.t} p JOIN {c.dim} d ON p.{c.cat} = d.id WHERE d.label = 'HQ{c.n}'"
    sch = G.schema(c) + f"\nCREATE TABLE {c.dim} (\n  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  label VARCHAR(30) NOT NULL\n);"
    expl = [(1, "SIMPLE", "d", "ALL", "NULL", "NULL", 500, "10.00", "Using where"),
            (1, "SIMPLE", "p", "ALL", "NULL", "NULL", scanned(c), "10.00", "Using where; Using join buffer (hash join)")]
    ans = answer("INDEX", f"CREATE INDEX idx_{c.t}_{c.cat} ON {c.t} ({c.cat})",
                 f"작은 {c.dim}에서 찾은 id마다 {c.t}를 전체 스캔하므로 조인 컬럼 {c.cat} 인덱스가 필요합니다.",
                 f"조인 때마다 읽는 행이 약 {scanned(c):,}건에서 크게 줄 것으로 예상됩니다.", f"table p: type=ALL, key=NULL, rows={scanned(c)}")
    return case(c, "join-fk-parent-side", "큰 테이블 쪽 조인 컬럼 인덱스 없음", sch, q, expl, accept_index(c, [c.cat]), ans,
                idxs=[[f"{c.t}.id"], [f"{c.dim}.id"]], counts={c.t: c.rows, c.dim: 500})


def k_eq_ne(c):
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.fk} = {c.n} AND {c.st} <> '{c.s}'"
    return case(c, "eq-plus-ne", "등치 + 부등", G.schema(c), q, [full(c, "10.00")], accept_index(c, [c.fk], [c.fk, c.st]),
                index_answer(c, [c.fk], f"{c.fk} 등치로 먼저 좁혀야 하는데 인덱스가 없습니다. 부등 조건은 인덱스로 줄이기 어렵습니다."))


def k_count_distinct(c):
    q = f"SELECT COUNT(DISTINCT {c.cat}) FROM {c.t}"
    return case(c, "count-distinct", "COUNT(DISTINCT)", G.schema(c), q, [full(c, "100.00", "NULL")], accept_index(c, [c.cat]),
                index_answer(c, [c.cat], f"{c.cat}에 인덱스가 있으면 정렬된 값만 읽어 서로 다른 값을 셀 수 있습니다."))


def k_eq_group(c):
    q = f"SELECT {c.cat}, COUNT(*) FROM {c.t} WHERE {c.fk} = {c.n} GROUP BY {c.cat}"
    return case(c, "eq-group-by", "등치 + GROUP BY", G.schema(c), q, [full(c, "10.00", "Using where; Using temporary")],
                accept_index(c, [c.fk, c.cat]), index_answer(c, [c.fk, c.cat], f"{c.fk} 등치 뒤에 그룹 컬럼 {c.cat}를 두면 임시 테이블 없이 집계합니다."))


def k_mixed_sort(c):
    q = f"SELECT id, {c.name} FROM {c.t} WHERE {c.fk} = {c.n} ORDER BY {c.st} ASC, {c.ts} DESC LIMIT 20"
    return case(c, "mixed-direction-sort", "정렬 방향이 섞인 ORDER BY", G.schema(c), q, [full(c, "10.00", "Using where; Using filesort")],
                accept_index(c, [c.fk, c.st, c.ts]),
                index_answer(c, [c.fk, c.st, c.ts], f"{c.fk} 등치 뒤에 정렬 방향까지 맞춘 인덱스가 있으면 filesort가 사라집니다.",
                             ddl_cols=[c.fk, c.st, f"{c.ts} DESC"]))


TEMPLATES = [k_three_col, k_distinct, k_order_two, k_narrow_range, k_max_global, k_eq_pair, k_group_two, k_like_prefix_eq,
             k_string_lookup, k_concat, k_interval, k_low_card_group, k_not_equal, k_wide_range, k_in_list, k_join_parent,
             k_eq_ne, k_count_distinct, k_eq_group, k_mixed_sort]
TEXT_LIMIT = 150


def validate(c):
    a = c["answer"]
    ok, why = E.guard(a["type"], a["statement"])
    if not ok:
        raise ValueError(f"{c['id']}: 안전장치 실패 ({why})")
    if not E.check_correct(c, a)[0]:
        raise ValueError(f"{c['id']}: 정답이 자기 판정 규칙을 통과하지 못함")
    for f in ("rationale", "expected_improvement", "evidence"):
        if len(a[f]) > TEXT_LIMIT:
            raise ValueError(f"{c['id']}: {f}가 {TEXT_LIMIT}자 초과")


def generate(variants):
    cases = []
    for k in range(variants):
        for vi, v in enumerate(VOCABS):
            c = ctx(vi, v, k)
            for tpl in TEMPLATES:
                item = tpl(c)
                item["id"] = f"t-{item['kind']}-{vi + 1}-{k + 1}"
                validate(item)
                cases.append(item)
    return cases


def to_line(item):
    system = E.SYSTEM_PROMPT.replace("{LANG_RULE}", E.LANG_RULES["ko"])
    msgs = [{"role": "system", "content": system}, {"role": "user", "content": E.build_prompt(item)},
            {"role": "assistant", "content": json.dumps(item["answer"], ensure_ascii=False)}]
    return json.dumps({"id": item["id"], "kind": item["kind"], "messages": msgs}, ensure_ascii=False)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--variants", type=int, default=15)
    ap.add_argument("--out", default=str(HERE / "data" / "train.jsonl"))
    args = ap.parse_args()
    cases = generate(args.variants)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(to_line(c) for c in cases) + "\n", encoding="utf-8")
    by_type = {}
    for c in cases:
        by_type[c["answer"]["type"]] = by_type.get(c["answer"]["type"], 0) + 1
    print(f"{len(cases)}건, 유형 {len(TEMPLATES)}종, 응답 종류 {by_type} -> {out}")


if __name__ == "__main__":
    main()
