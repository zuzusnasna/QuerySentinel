"""답을 실제로 적용해 재고 맞았는지 가린다. 백엔드의 판정(Verification)보다 엄격하다."""
import re

from db import explain, measure, read_tables

ACHIEVED = 0.7  # 정답안이 줄인 양의 이 비율은 줄여야 맞은 것으로 본다
ACHIEVED_TIME = 0.5  # 읽은 행으로 가릴 때도, 시간은 이 비율 넘게 줄어야 한다


def apply_and_measure(s, case, fix, samples=5):
    """인덱스는 만들어 재고 지운다. same은 결과가 같은지(정렬이 정해진 쿼리는 순서까지)."""
    query = fix.get("sql") or case["query"]
    indexes = []  # (인덱스, 표). OR의 두 갈래처럼 인덱스를 여러 개 만드는 수정안은 모두 지운다
    try:
        for statement in fix["ddl"].split(";\n") if fix.get("ddl") else []:
            s.raw(statement)
            text = statement.replace('"', "`")
            if m := re.match(r"\s*CREATE\s+(?:UNIQUE\s+)?INDEX\s+`?(\w+)`?\s+ON\s+`?(\w+)`?", text, re.I):
                indexes.append((m[1], m[2]))
            elif m := re.match(r"\s*ALTER\s+TABLE\s+`?(\w+)`?", text, re.I):  # 한 문장에 ADD INDEX가 여럿일 수 있다
                indexes += [(name, m[1]) for name in re.findall(r"\bADD\s+(?:UNIQUE\s+)?(?:INDEX|KEY)\s+`?(\w+)`?", text, re.I)]
        for table in {t for _, t in indexes}:
            s.raw(f"ANALYZE TABLE {table}")
        plan = explain(s, query)
        r = measure(s, query, samples)
    finally:
        for name, table in indexes:
            s.raw(f"DROP INDEX {name} ON {table}")
    # 만든 인덱스를 옵티마이저가 쓰지 않으면, 시간이 줄어도 측정 오차다
    # MIN, MAX만 구하면 인덱스 끝을 미리 읽고 테이블을 계획에서 뺀다
    r["used"] = not indexes or any(name in (row["key"] or "").split(",") or "optimized away" in (row["extra"] or "") for name, _ in indexes for row in plan)
    r["plan"] = plan
    r["rewrite"] = not indexes
    b = case["before"]["result"]
    # 인덱스는 결과를 바꾸지 않는다. RAND나 순위가 같은 행 중 무엇이 나올지만 달라질 수 있다
    r["same"] = r["result"][:2] == b[:2] or bool(indexes and r["result"][0] == b[0] and re.search(r"\b(?:RAND|RANDOM|LIMIT)\b", case["query"], re.I))
    r["same_order"] = r["result"][2] == b[2]
    return r


def refresh(s, case):
    """PC의 빠르기가 때마다 달라 적용 전 시간은 답을 재기 직전에 다시 잰다. 데이터가 바뀌었으면 멈춘다."""
    before = measure(s, case["query"])
    if before["result"][:2] != case["before"]["result"][:2] and not re.search(r"\bRAND(?:OM)?\(", case["query"], re.I):
        raise RuntimeError(f"{case['id']}: 데이터가 문제를 만들 때와 다릅니다. db.py로 다시 만드세요.")
    speed = before["ms"] / case["before"]["ms"]
    good = [{**g, "after": {**g["after"], **{k: g["after"][k] * speed for k in ("ms", "min_ms", "max_ms")}}} for g in case["good"]]
    # 생성 컬럼의 식과 대소문자를 가리지 않는 컬럼은 문제를 만든 뒤에 백엔드가 읽기 시작했다
    now = {t["name"]: t for t in read_tables(s, "live_" + case["domain"], [t["name"] for t in case["tables"]])}
    tables = [{**t, **{k: now[t["name"]][k] for k in ("generated", "ignoringCase") if k in now[t["name"]]}} for t in case["tables"]]
    return {**case, "tables": tables, "before": {**before, "plan": case["plan"]}, "good": good}


def improvement(before, after, metric):
    return (before[metric] - after[metric]) / before[metric] * 100 if before[metric] > 0 else 0


def access(plan, existing=None):
    """existing(원래 있던 인덱스 이름)을 주면 새 인덱스의 이름은 가리지 않는다."""
    return [(row["selectType"], row["accessType"], [k if existing is None or k in existing else "새 인덱스" for k in (row["key"] or "").split(",") if k]) for row in plan]


def helps(before, after):
    """백엔드가 '개선 확인'으로 보는 기준(Verification.complete)과 같다."""
    faster = improvement(before, after, "ms")
    # 백엔드는 파생 테이블이 읽은 행을 셀 수 없어, 그런 재작성은 행이 늘지 않았다고 보지 않는다
    partial = any(row["selectType"].endswith("DERIVED") for row in before["plan"] + after["plan"])
    reads_no_more = not after.get("rewrite") if partial else improvement(before, after, "examined") > -10
    return after["used"] and (faster >= 50 or (faster >= 10 and reads_no_more and after["max_ms"] < before["min_ms"] and access(before["plan"]) != access(after["plan"]))
                              or (improvement(before, after, "reads") >= 50 and faster > -10))


def is_correct(case, after):
    """none 문제는 고친 답이 나오면 틀린 것이다. 나머지는 가장 좋은 정답안이 줄인 양의 70% 이상을 줄여야 한다."""
    if case["group"] == "none" or not after["same"] or not helps(case["before"], after):
        return False
    # 정답안과 실행 계획도 읽은 행도 같으면 같은 답이다. 시간 차이는 그 순간의 PC 부하다
    existing = {i["name"] for t in case["tables"] for i in t["indexes"]}
    if any(access(g["after"]["plan"], existing) == access(after["plan"], existing) and after["reads"] <= g["after"]["reads"] for g in case["good"]):
        return True
    b = case["before"]
    best = {m: min(g["after"][m] for g in case["good"]) for m in ("ms", "reads")}
    metric = "reads" if best["reads"] <= 0.5 * b["reads"] else "ms"
    return b[metric] - after[metric] >= ACHIEVED * (b[metric] - best[metric]) and b["ms"] - after["ms"] >= ACHIEVED_TIME * (b["ms"] - best["ms"])
