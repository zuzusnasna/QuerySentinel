"""문제의 정답안과 대표 오답을 실제 MySQL 8.4에 적용해 재고, 확인된 문제만 파일로 쓴다.

사용: python verify_cases.py 유형파일(types_a) 출력.json [--only 유형접두사] [--domain shop]
"""
import argparse
import importlib
import itertools
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from db import SqlError, connect, explain, measure, read_tables, tables_of  # noqa: E402
from judge import apply_and_measure, helps, improvement  # noqa: E402


def ddl(short):
    m = re.fullmatch(r"(\w+)\((.+)\)", short)
    return f"CREATE INDEX ix_ref ON {m.group(1)} ({m.group(2)})" if m and not short.upper().startswith("(SELECT") else None


def fix_of(text):
    return {"ddl": ddl(text), "sql": None} if ddl(text) else {"ddl": None, "sql": text}


def brute_force(s, case, limit=2):
    """none 문제는 쿼리에 나온 컬럼 하나와 둘의 인덱스를 모두 만들어 봐도 효과가 없어야 한다."""
    found = []
    for t in case["tables"]:
        cols = [c for c, d in t["columns"].items() if d not in ("text", "json") and re.search(rf"\b{c}\b", case["query"], re.I)]
        for n in range(1, limit + 1):
            for combo in itertools.permutations(cols, n):
                if any(ix["columns"][:n] == list(combo) for ix in t["indexes"]) or combo[0] == "id":
                    continue
                r = apply_and_measure(s, case, {"ddl": f"CREATE INDEX ix_ref ON {t['name']} ({', '.join(combo)})", "sql": None}, samples=3)
                if helps(case["before"], r):
                    found.append([t["name"], combo, r["ms"], r["reads"]])
    return found


def build(kind, group, number, item):
    domain, query, good, bad = item
    schema = "live_" + domain
    s = connect(domain)
    names = [r[0] for r in s.run(f"SELECT tablename FROM pg_tables WHERE schemaname = '{schema}'" if domain.startswith("pg_") else "SHOW TABLES")]
    case = {"id": f"{kind}-{number}", "kind": kind, "group": group, "domain": domain, "query": query,
            "tables": read_tables(s, schema, tables_of(query, names)), "plan": explain(s, query)}
    case["before"] = {**measure(s, query), "plan": case["plan"]}
    problems = []
    case["good"] = []
    for text in good:
        fix = fix_of(text)
        after = apply_and_measure(s, case, fix)
        case["good"].append({**fix, "after": after})
        if not after["same"] or not helps(case["before"], after):
            problems.append(f"정답 효과 없음: {text} {after}")
    case["bad"] = []
    for text in bad:
        fix = fix_of(text)
        after = apply_and_measure(s, case, fix)
        case["bad"].append({**fix, "after": after})
    if group == "none":
        found = brute_force(s, case)
        problems += [f"효과 있는 인덱스가 있음: {f}" for f in found]
    else:
        from judge import is_correct
        for g in case["good"]:
            if not is_correct(case, g["after"]):
                problems.append(f"정답이 판정을 통과하지 못함: {g['ddl'] or g['sql']} {g['after']}")
        for b in case["bad"]:
            if is_correct(case, b["after"]):
                problems.append(f"오답이 판정을 통과함: {b['ddl'] or b['sql']} {b['after']}")
    s.close()
    return case, problems


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("types")
    ap.add_argument("out")
    ap.add_argument("--only")
    ap.add_argument("--domain", help="이 도메인의 문제만. 도메인이 다르면 테이블이 겹치지 않아 동시에 돌릴 수 있다")
    args = ap.parse_args()
    out = Path(args.out)
    done = {c["id"]: c for c in json.loads(out.read_text(encoding="utf-8"))} if out.exists() else {}
    for kind, group, cases in importlib.import_module(args.types).TYPES:
        if args.only and not any(kind.startswith(p) for p in args.only.split(",")):
            continue
        for number, item in enumerate(cases, 1):
            if args.domain and item[0] != args.domain:
                continue
            old = done.get(f"{kind}-{number}")
            if old and old["query"] == item[1] and not args.only:
                continue
            try:
                case, problems = build(kind, group, number, item)
            except (SqlError, ValueError) as e:
                print(f"X {kind}-{number} 실행 오류: {e}", flush=True)
                continue
            b = case["before"]
            best = min((g["after"]["ms"] for g in case["good"]), default=None)
            print(f"{'X' if problems else 'O'} {case['id']:28} {b['ms']:8}ms reads={b['reads']:<8} rows={b['rows']:<6} 정답 {best}ms "
                  f"{[g['after']['reads'] for g in case['good']]} 오답 {[(x['after']['ms'], x['after']['reads']) for x in case['bad']]}", flush=True)
            for p in problems:
                print("    ", p[:330], flush=True)
            if not problems:
                done[case["id"]] = case
                out.write_text(json.dumps(list(done.values()), ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
