"""문제마다 두 DB에서 원래 쿼리가 느린지, 결과가 같고 2배 이상 빠른 정답안이 있는지 재서, 확인된 것만 run_rules.py 형식으로 쓴다.

사용: QS_EVAL_MYSQL=qs-real-mysql QS_EVAL_PG=qs-real-pg QS_EVAL_PG_PORT=5497 python verify.py problems_dev cases_dev.json
      봉인 문제는 `verify.py problems_hold holdout/cases_hold.json`.
      (--only 이름,이름 은 다시 재서 그 문제만 갈아 끼운다)
"""
import argparse
import importlib
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE / "holdout"))
sys.path.insert(0, str(HERE / "holdout2"))
sys.path.insert(0, str(HERE / "holdout3"))
sys.path.insert(0, str(HERE / "holdout4"))
sys.path.insert(0, str(HERE / "holdout5"))
sys.path.insert(0, str(HERE / "holdout6"))
sys.path.insert(0, str(HERE / "holdout7"))
sys.path.insert(0, str(HERE / "holdout8"))
sys.path.insert(0, str(HERE / "holdout9"))
from db import SqlError, connect, explain, measure, read_tables, tables_of  # noqa: E402
from judge import apply_and_measure, helps  # noqa: E402

SLOW_MS = 20  # 이보다 빠른 쿼리는 문제로 치지 않는다
SPEEDUP = 2  # 정답안 하나는 이만큼은 빨라야 한다


def pick(value, engine):
    return value.get(engine) if isinstance(value, dict) else value


def fix_of(spec, engine):
    spec = pick(spec, engine)
    if isinstance(spec, tuple):
        a, b = (fix_of(x, engine) for x in spec)
        return {**a, **b} if a and b else None
    text = spec
    if text is None:
        return None
    if not text.startswith("+"):
        return {"sql": text}
    statements = []
    for i, part in enumerate(text.split(";")):
        m = re.match(r"\s*\+(\w+)\((.*?)\)(\s+WHERE .*)?$", part)
        statements.append(f"CREATE INDEX qsfix{i} ON {m[1]} ({m[2]}){m[3] or ''}")
    return {"ddl": ";\n".join(statements)}


def check(domain, engine, problem, tables):
    name, kind, query, fixes = problem
    query = pick(query, engine)
    if query is None:
        return None, "해당 DB 없음"
    full = domain if engine == "mysql" else "pg_" + domain
    s = connect(full)
    try:
        before = measure(s, query)
        if before["rows"] == 0:
            return None, "결과 0행"
        if before["ms"] < SLOW_MS:
            return None, f"안 느림 {before['ms']}ms"
        plan = explain(s, query)
        case = {"id": {"ride": "h1-", "saas": "h1-", "hotel": "h2-", "lms": "h2-", "bank": "h2-", "wms": "h2-", "hr": "h3-", "telco": "h3-", "delivery": "h3-", "game": "h3-", "library": "h4-", "air": "h4-", "estate": "h4-", "energy": "h4-", "corebank": "h4-", "cardpay": "h4-", "fds": "h4-", "broker": "h4-", "insurance": "h5-", "remit": "h5-", "pension": "h5-", "voucher": "h5-", "parking": "h5-", "factory": "h5-", "ads": "h5-", "gym": "h5-", "acquire": "h6-", "installment": "h6-", "treasury": "h6-", "claims": "h6-", "messenger": "h6-", "civil": "h6-", "recruit": "h6-", "rental": "h6-", "payroll": "h7-", "custody": "h7-", "invoice": "h7-", "p2p": "h7-", "lab": "h7-", "harbor": "h7-", "farm": "h7-", "cinema": "h7-", "ledger": "h8-", "fund": "h8-", "levy": "h8-", "leasing": "h8-", "pharmacy": "h8-", "helpdesk": "h8-", "vod": "h8-", "evcharge": "h8-", "budget": "h9-", "surety": "h9-", "wallet": "h9-", "ipo": "h9-", "repair": "h9-", "blood": "h9-", "waste": "h9-", "league": "h9-"}.get(domain, "d-") + name, "query": query, "before": {**before, "plan": plan}}
        good, notes = [], []
        for spec in fixes:
            fix = fix_of(spec, engine)
            if not fix:
                continue
            try:
                after = apply_and_measure(s, case, fix)
            except SqlError as e:
                notes.append(f"오류 {str(e)[:150]}")
                continue
            if not after["same"]:
                notes.append(f"결과 다름 {after['result'][0]}행/{before['rows']}행")
            elif not helps(case["before"], after) or after["ms"] * SPEEDUP > before["ms"]:
                notes.append(f"부족 {before['ms']}→{after['ms']}ms used={after['used']}")
            else:
                good.append({**fix, "after": after})
        if not good:
            return None, f"{before['ms']}ms: " + "; ".join(notes)
        case = {"id": ("pg-" if engine == "pg" else "") + case["id"], "kind": kind, "group": "rewrite" if all(g.get("sql") for g in good) else "index",
                "domain": full, "query": query, "tables": read_tables(s, "live_" + full, tables_of(query, tables)), "plan": plan,
                "before": case["before"], "good": good, "bad": [], "rules": []}
        best = min(g["after"]["ms"] for g in good)
        return case, f"{before['ms']}→{best}ms" + (" | " + "; ".join(notes) if notes else "")
    finally:
        s.close()


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("module")
    ap.add_argument("out")
    ap.add_argument("--only")
    args = ap.parse_args()
    from domains_hold2 import HOLDOUT2
    from domains_hold3 import HOLDOUT3
    from domains_dev2 import DEV2
    from domains_hold4 import HOLDOUT4
    from domains_hold5 import HOLDOUT5
    from domains_hold6 import HOLDOUT6
    from domains_hold7 import HOLDOUT7
    from domains_hold8 import HOLDOUT8
    from domains_hold9 import HOLDOUT9
    from domains_real import DEV, HOLDOUT
    out = HERE / args.out
    done = {c["id"]: c for c in json.loads(out.read_text(encoding="utf-8"))} if args.only and out.exists() else {}
    for domain, problems in importlib.import_module(args.module).DOMAINS.items():
        tables = [re.match(r"CREATE TABLE (\w+)", q)[1] for q in (DEV | HOLDOUT | HOLDOUT2 | HOLDOUT3 | HOLDOUT4 | HOLDOUT5 | HOLDOUT6 | HOLDOUT7 | HOLDOUT8 | HOLDOUT9 | DEV2)[domain] if q.startswith("CREATE TABLE")]
        for problem in problems:
            if args.only and problem[0] not in args.only.split(","):
                continue
            for engine in ("mysql", "pg"):
                try:
                    case, note = check(domain, engine, problem, tables)
                except (SqlError, RuntimeError) as e:
                    case, note = None, f"오류 {str(e)[:200]}"
                print("O" if case else ".", engine, domain, problem[0], note, flush=True)
                if case:
                    done[case["id"]] = case
                out.write_text(json.dumps(list(done.values()), ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
