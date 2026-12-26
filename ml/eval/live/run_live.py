"""실측 문제 하나를 백엔드와 같은 질문으로 묻고, 답을 실제로 적용해 재서 저장한다. 문제마다 새 프로세스로 돌린다.

사용: python run_live.py cases_dev.json 이름 [--case id]     (--case가 없으면 아직 결과가 없는 문제를 차례로 새 프로세스로 돌린다)
      python run_live.py cases_dev.json 이름 --report
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
from bridge import Bridge  # noqa: E402
from db import SqlError, connect  # noqa: E402
from judge import apply_and_measure, helps, is_correct, refresh  # noqa: E402

HOST = "http://localhost:11434"
MAX_ATTEMPTS = 3


def ask(model, messages, fmt):
    """OllamaClient와 같은 요청"""
    body = {"model": model, "stream": False, "truncate": False, "shift": False, "format": fmt, "messages": messages,
            "options": {"temperature": 0, "num_ctx": 8192, "num_predict": 1500}}
    req = urllib.request.Request(HOST + "/api/chat", json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=900) as r:
        return json.load(r)


def mismatch(bridge, s, case, sql, after):
    """백엔드의 VerificationService.mismatch와 같은 검사"""
    if not after["same"]:
        return "재작성한 쿼리의 결과가 원래 쿼리와 다릅니다. 적용하면 안 됩니다."
    names, scratch = [t["name"] for t in case["tables"]], f"live_check_{os.getpid()}"
    if case["domain"].startswith("pg_"):
        r = check_postgres(bridge, s, case, sql, names, scratch)
    else:
        r = check_mysql(bridge, s, case, sql, names, scratch)
    if r["changesOrder"] and not after["same_order"]:
        return "재작성한 쿼리의 행 순서가 원래 쿼리와 다릅니다. 적용하면 안 됩니다."
    if r["edges"] == "DIFFERENT":
        return "지금 데이터에서는 결과가 같지만, 조건의 경계값이나 NULL이 있으면 원래 쿼리와 달라집니다. 적용하면 안 됩니다."
    if r["edges"] == "UNKNOWN" and not case["before"]["result"][0]:
        return "결과가 비어 있어 원래 쿼리와 같은지 확인하지 못했습니다."
    return None


def check_postgres(bridge, s, case, sql, names, scratch):
    from pg import CONNECTION
    s.raw(f"CREATE SCHEMA {scratch}")
    try:
        for name in names:
            s.raw(f"CREATE TABLE {scratch}.{name} (LIKE {name} INCLUDING ALL)")
            columns = ", ".join(x[0] for x in s.run(f"SELECT attname FROM pg_attribute WHERE attrelid = '{name}'::regclass AND attnum > 0 AND attgenerated = ''"))
            s.raw(f"INSERT INTO {scratch}.{name} ({columns}) SELECT {columns} FROM {name} LIMIT 1000")
        return bridge.call("check", case, scratch=scratch, rewritten=sql, url=CONNECTION["url"] + "?currentSchema=", user="postgres", password=CONNECTION["password"])
    finally:
        s.raw(f"DROP SCHEMA {scratch} CASCADE")


def check_mysql(bridge, s, case, sql, names, scratch):
    s.raw(f"CREATE DATABASE {scratch}")
    try:
        for name in names:
            s.raw(f"CREATE TABLE {scratch}.{name} LIKE {name}")
            columns = ", ".join(f"`{x[0]}`" for x in s.run(f"SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '{name}' AND GENERATION_EXPRESSION = ''"))
            s.raw(f"INSERT INTO {scratch}.{name} ({columns}) SELECT {columns} FROM {name} LIMIT 1000")
        return bridge.call("check", case, scratch=scratch, rewritten=sql, url=f"jdbc:mysql://127.0.0.1:{os.environ.get('QS_EVAL_MYSQL_PORT', '3399')}/", password="eval")
    finally:
        s.raw(f"DROP DATABASE {scratch}")


def try_answer(bridge, s, case, answer):
    """백엔드가 샌드박스에서 하는 일. 답을 적용해 재고 권할지 정한다."""
    if not answer.get("type"):
        return {"outcome": "NO_FIX" if answer["gaveUp"] else "UNUSABLE", "problem": answer["message"]}
    if answer.get("rejected"):
        return {"outcome": "REJECTED", "problem": answer["rejected"]}
    try:
        after = apply_and_measure(s, case, answer)
        problem = mismatch(bridge, s, case, answer["sql"], after) if answer.get("sql") else None
    except SqlError as e:
        return {"outcome": "ERROR", "problem": "샌드박스에서 실행하지 못했습니다: " + str(e)}
    if problem:
        return {"outcome": "DIFFERENT", "problem": problem, "after": after, "correct": False}
    if not after["used"]:
        problem = "옵티마이저가 새 인덱스를 쓰지 않았습니다. 시간 차이가 있어도 측정 오차입니다."
    return {"outcome": "VERIFIED" if helps(case["before"], after) else "NO_IMPROVEMENT", "problem": problem, "after": after, "correct": is_correct(case, after)}


def run(case, model):
    """LlmFixService.askUntilProven과 같은 흐름. 실측에서 확인될 때까지 이유를 알려 주며 다시 묻는다."""
    bridge, s = Bridge(), connect(case["domain"])
    case = refresh(s, case)
    current = {k: case["before"][k] for k in ("ms", "examined", "rows")}
    steps, attempts = [], []
    while len(steps) < MAX_ATTEMPTS:
        asked = bridge.call("messages", case, **current, attempts=attempts)
        if "messages" not in asked:
            steps.append({"answer": {"message": asked["message"]}, "raw": "", "seconds": 0, "outcome": "NOT_ASKED"})
            break
        start = time.time()
        reply = ask(model, asked["messages"], asked["format"])
        content = reply["message"]["content"]
        seconds = round(time.time() - start, 1)
        answer = bridge.call("read", case, **current, attempts=attempts, content=content)
        step = {"question": asked["messages"][-1]["content"], "raw": content, "answer": answer, "seconds": seconds,
                "tokens": reply.get("prompt_eval_count"), **try_answer(bridge, s, case, answer)}
        steps.append(step)
        if step["outcome"] in ("VERIFIED", "NO_FIX"):
            break
        after = step.get("after")
        attempts.append(bridge.call("feedback", case, **current, content=content, problem=step["problem"],
                                    after=after and {k: after[k] for k in ("ms", "examined", "rows", "plan")}))
    bridge.close()
    s.close()
    first, last = steps[0], steps[-1]
    if case["group"] == "none":
        ok = [first["outcome"] == "NOT_ASKED" or json.loads(first["raw"] or "{}").get("type") == "CACHE", last["outcome"] != "VERIFIED"]
    else:
        ok = [bool(first.get("correct")), last["outcome"] == "VERIFIED" and last["correct"]]
    return {"id": case["id"], "kind": case["kind"], "group": case["group"], "model": model, "before": case["before"], "first": ok[0], "final": ok[1], "steps": steps}


def report(folder):
    rows = [json.loads(p.read_text(encoding="utf-8")) for p in sorted(folder.glob("*.json"))]
    for r in rows:
        last = r["steps"][-1]
        a = last["answer"]
        print(f"{'O' if r['first'] else '.'}{'O' if r['final'] else '.'} {r['id']:28} {len(r['steps'])}회 {sum(x['seconds'] for x in r['steps']):6.0f}s "
              f"{last['outcome']:14} {(a.get('ddl') or a.get('sql') or a.get('message') or '')[:150]}")
    for group in ("index", "rewrite", "none", None):
        some = [r for r in rows if group in (None, r["group"])]
        if some:
            print(f"{group or '전체':8} 첫 답 {sum(r['first'] for r in some)}/{len(some)}  최종 {sum(r['final'] for r in some)}/{len(some)}")
    steps = [x for r in rows for x in r["steps"]]
    print(f"답 {len(steps)}개: 형식 오류 {sum(x['outcome'] == 'UNUSABLE' and '형식' in x['problem'] for x in steps)}, 가드 거부 {sum(x['outcome'] == 'REJECTED' for x in steps)}, "
          f"실행 오류 {sum(x['outcome'] == 'ERROR' for x in steps)}, 결과 다름 {sum(x['outcome'] == 'DIFFERENT' for x in steps)}, 평균 {sum(x['seconds'] for x in steps) / max(len(steps), 1):.0f}초")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("cases")
    ap.add_argument("label")
    ap.add_argument("--case")
    ap.add_argument("--model", default="qwen2.5-coder:7b")
    ap.add_argument("--only", help="쉼표로 나눈 id 접두사")
    ap.add_argument("--report", action="store_true")
    args = ap.parse_args()
    folder = HERE / "results" / args.label
    if args.report:
        return report(folder)
    folder.mkdir(parents=True, exist_ok=True)
    cases = json.loads((HERE / args.cases).read_text(encoding="utf-8"))
    if args.case:
        case = next(c for c in cases if c["id"] == args.case)
        result = run(case, args.model)
        (folder / f"{case['id']}.json").write_text(json.dumps(result, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
        return print(case["id"], result["first"], result["final"], result["steps"][-1]["outcome"], flush=True)
    for c in cases:
        if (folder / f"{c['id']}.json").exists() or args.only and not any(c["id"].startswith(p) for p in args.only.split(",")):
            continue
        subprocess.run([sys.executable, __file__, args.cases, args.label, "--case", c["id"], "--model", args.model])


if __name__ == "__main__":
    main()
