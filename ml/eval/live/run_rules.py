"""LLM 없이 규칙만으로 잰다. 규칙이 낸 수정안을 모두 적용해 재고, 서비스처럼 검증을 통과한 것 가운데 맞은 것이 있는지 본다.

사용: python run_rules.py 이름 cases_dev.json [cases_pg_dev.json ...]     (결과가 있는 문제는 건너뛴다)
      python run_rules.py 이름 cases.json --reuse 기준이름     (수정안이 기준 결과와 같은 문제는 다시 재지 않는다)
      python run_rules.py 이름 cases.json --reuse-unchanged-sql 기준이름     (위와 같되 재작성 안이 있던 문제는 다시 잰다. 결과 비교 코드가 바뀐 때)
      python run_rules.py 이름 --report
"""
import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
from bridge import Bridge  # noqa: E402
from db import SqlError, connect, explain, measure, read_tables, tables_of  # noqa: E402
from judge import apply_and_measure, helps, is_correct, refresh  # noqa: E402
from run_live import mismatch  # noqa: E402


TABLES = ["customers", "products", "orders", "order_items", "reviews", "shipments", "vehicles", "drivers", "trips", "pings", "service_logs",
          "workspaces", "members", "tickets", "ticket_events", "invoices", "articles", "patients", "doctors", "visits", "prescriptions", "lab_results", "appointments", "bills"]


def judge_draft(bridge, s, case, draft):
    if not draft.get("ddl") and not draft.get("sql"):
        return {"outcome": "ADVICE"}
    try:
        after = apply_and_measure(s, case, draft)
        problem = mismatch(bridge, s, case, draft["sql"], after) if draft.get("sql") else None
    except SqlError as e:
        return {"outcome": "ERROR", "problem": str(e)}
    if problem:
        return {"outcome": "DIFFERENT", "problem": problem, "after": after}
    ok = after["used"] and helps(case["before"], after)
    return {"outcome": "VERIFIED" if ok else "NO_IMPROVEMENT", "correct": ok and (not case["good"] or is_correct(case, after)), "after": after}


def prepare(s, case):
    """정답안 없이 쿼리만 적은 문제는 지금 DB에서 스키마, 실행 계획, 적용 전 측정값을 읽는다."""
    if "tables" in case:
        return refresh(s, case)
    names = tables_of(case["query"], TABLES)
    before = measure(s, case["query"])
    plan = explain(s, case["query"])
    return {**case, "tables": read_tables(s, "live_" + case["domain"], names), "plan": plan, "good": [], "before": {**before, "plan": plan}}


def run(bridge, case):
    s = connect(case["domain"])
    try:
        case = prepare(s, case)
        current = {k: case["before"][k] for k in ("ms", "examined", "rows")}
        found = bridge.call("rules", case, **current, matching=None)
        count_sql, matching = found.get("countSql"), None
        if count_sql:
            try:
                matching = int(s.run(found["countSql"])[0][0])
                found = bridge.call("rules", case, **current, matching=matching)
            except SqlError:
                pass
        drafts = [{**d, **judge_draft(bridge, s, case, d)} for d in found["drafts"]]
    finally:
        s.close()
    verified = [d for d in drafts if d["outcome"] == "VERIFIED"]
    solved = not verified if case["group"] == "none" else any(d.get("correct") for d in verified)
    return {"id": case["id"], "kind": case["kind"], "group": case["group"], "domain": case["domain"], "query": case["query"],
            "current": current, "countSql": count_sql, "matching": matching,
            "solved": solved, "before_ms": case["before"]["ms"], "different": any(d["outcome"] == "DIFFERENT" for d in drafts), "drafts": drafts}


def slower(row, draft):
    """측정 잡음을 넘어 원래보다 느려진 수정안인지: 20% 넘게, 1ms 넘게"""
    after = (draft.get("after") or {}).get("ms")
    before = row.get("before_ms")
    return after is not None and before is not None and after > before * 1.2 and after - before > 1


def reuse(bridge, case, old, remeasure_sql=False):
    """지금 규칙의 수정안이 기준 결과와 글자까지 같으면 DB에서 다시 재지 않고 그 결과를 돌려준다. 다시 재야 하면 None.
    같은 수정안도 다시 판정해야 하는 변경(judge.py, 백엔드의 결과 비교)이 있었으면 --reuse를 쓰지 않는다.
    결과 비교는 재작성(sql) 안에만 쓰이므로, 비교 코드만 바뀌었으면 remeasure_sql로 그 문제만 다시 잰다."""
    if remeasure_sql and any(d.get("sql") for d in old.get("drafts", [])):
        return None
    if "current" not in old or "error" in old or old["query"] != case["query"] or any(d["outcome"] == "ERROR" or slower(old, d) for d in old["drafts"]):
        return None
    found = bridge.call("rules", case, **old["current"], matching=None)
    if found.get("countSql") != old["countSql"]:
        return None
    if old["matching"] is not None:
        found = bridge.call("rules", case, **old["current"], matching=old["matching"])
    texts = lambda drafts: [(d["rule"], d.get("ddl"), d.get("sql")) for d in drafts]
    return old if texts(found["drafts"]) == texts(old["drafts"]) else None


def report(folder, hidden=()):
    rows = [json.loads(p.read_text(encoding="utf-8")) for p in sorted(folder.glob("*/*.json"))]
    for name in sorted({p.parent.name for p in folder.glob("*/*.json")}):
        some = [json.loads(p.read_text(encoding="utf-8")) for p in sorted((folder / name).glob("*.json"))]
        fixable = [r for r in some if r["group"] != "none"]
        print(f"{name:24} 고칠 수 있는 문제 {sum(r['solved'] for r in fixable)}/{len(fixable)}  "
              f"none {sum(r['solved'] for r in some if r['group'] == 'none')}/{len(some) - len(fixable)}  결과 다름 {sum(r['different'] for r in some)}  "
              f"느려진 안 {sum(slower(r, d) for r in some for d in r['drafts'])}"
              f"(채택 {sum(slower(r, d) and d['outcome'] == 'VERIFIED' for r in some for d in r['drafts'])})")
    for r in rows:
        # 보류 세트는 건수만 본다. 실패 사례를 보고 규칙을 맞추지 않는다
        if (not r["solved"] or r["different"]) and not r["id"].startswith(hidden):
            print(f"  {'DIFF' if r['different'] else 'miss'} {r['id']:28} {r['query'][:140]}")
            for d in r["drafts"]:
                print(f"        {d['rule']} {d['outcome']} {(d.get('ddl') or d.get('sql') or '')[:130]}")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("label")
    ap.add_argument("cases", nargs="*")
    ap.add_argument("--report", action="store_true")
    ap.add_argument("--only", help="쉼표로 나눈 id 접두사")
    group = ap.add_mutually_exclusive_group()
    group.add_argument("--reuse", help="기준 결과의 이름")
    group.add_argument("--reuse-unchanged-sql", help="기준 결과의 이름. 재작성 안이 있던 문제는 다시 잰다")
    args = ap.parse_args()
    folder = HERE / "results" / args.label
    if args.report:
        return report(folder, ("h1-", "pg-h1-", "h2-", "pg-h2-", "h3-", "pg-h3-", "h4-", "pg-h4-", "h5-", "pg-h5-", "h6-", "pg-h6-", "h7-", "pg-h7-", "h8-", "pg-h8-", "h9-", "pg-h9-"))
    bridge = Bridge()
    baseline = args.reuse or args.reuse_unchanged_sql
    reused = measured = 0
    for name in args.cases:
        out = folder / Path(name).stem
        out.mkdir(parents=True, exist_ok=True)
        for case in json.loads((HERE / name).read_text(encoding="utf-8")):
            path = out / f"{case['id']}.json"
            if path.exists() or args.only and not any(case["id"].startswith(p) for p in args.only.split(",")):
                continue
            try:
                base = HERE / "results" / (baseline or "") / path.parent.name / path.name
                old = json.loads(base.read_text(encoding="utf-8")) if baseline and base.exists() else None
                result = old and reuse(bridge, case, old, bool(args.reuse_unchanged_sql))
                reused += bool(result)
                measured += not result
                result = result or run(bridge, case)
            except (RuntimeError, SqlError, OSError) as e:
                # 자바 쪽이 잡지 못한 예외로 죽었으면 다시 띄운다. 안 그러면 남은 문제를 모두 못 잰다
                if isinstance(e, OSError) or "브리지가 끝났습니다" in str(e):
                    bridge.p.kill()
                    bridge = Bridge()
                # 재지 못한 문제는 풀지 못한 것으로 센다
                result = {"id": case["id"], "kind": case["kind"], "group": case["group"], "domain": case["domain"], "query": case["query"],
                          "solved": False, "different": False, "drafts": [], "error": str(e)}
            path.write_text(json.dumps(result, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
            print(name, case["id"], "O" if result["solved"] else ".", "DIFF" if result["different"] else "", result.get("error", "")[:120], flush=True)
    bridge.close()
    if baseline:
        print(f"다시 재지 않고 가져온 결과 {reused}건, 다시 잰 문제 {measured}건")


if __name__ == "__main__":
    main()
