"""로컬 Ollama 모델의 수정안 품질 평가. DB는 필요 없고, 질문을 만들고 답을 읽는 일은 백엔드 코드(live/bridge.py)가 한다.

사용: python -I ml/eval/run_eval.py --model qwen2.5-coder:7b [--cases ml/eval/cases.json] [--out ml/eval/results]
"""
import argparse
import json
import re
import sys
import time
import urllib.request
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from live.bridge import Bridge  # noqa: E402

SYSTEM_PROMPT = """You are a MySQL 8.4 performance tuning assistant.
Given a table schema, existing indexes, row counts, a slow query and its EXPLAIN output, propose ONE fix.
Rules:
- type is INDEX (add an index), REWRITE (rewrite the query) or CACHE (only when no index or rewrite can help, e.g. an aggregate over low-selectivity rows).
- For INDEX, statement must be a single CREATE INDEX or ALTER TABLE ... ADD INDEX statement. Never duplicate an existing index.
- For REWRITE, statement must be a single SELECT that returns exactly the same rows and columns for any data. Keep every other condition, join and ORDER BY as they are; never add a condition the query does not imply.
- If an existing index covers the filtered column but is not used because a function wraps the column or the types mismatch (implicit cast), the fix is REWRITE, not a new index.
- If the filtered column already has an index and the query still reads a large share of the table, do NOT add another index; use CACHE.
- Diagnosis hints, when present, are rule-derived possible causes. Verify them against the EXPLAIN output before using them.
- For CACHE, statement must be null.
- evidence must quote the specific EXPLAIN fields (type, key, rows, Extra) that justify the fix.
- Write rationale and expected_improvement in Korean.
- Keep rationale, expected_improvement and evidence each to ONE short sentence (under 150 characters). Never output DROP, DELETE, UPDATE, INSERT, TRUNCATE or GRANT."""

RESPONSE_SCHEMA = {
    "type": "object",
    "properties": {
        "type": {"type": "string", "enum": ["INDEX", "REWRITE", "CACHE"]},
        "statement": {"type": ["string", "null"]},
        "rationale": {"type": "string", "maxLength": 200},
        "expected_improvement": {"type": "string", "maxLength": 200},
        "evidence": {"type": "string", "maxLength": 200},
    },
    "required": ["type", "statement", "rationale", "expected_improvement", "evidence"],
}

FORBIDDEN = re.compile(
    r"\b(DROP|TRUNCATE|DELETE|UPDATE|INSERT|REPLACE|GRANT|REVOKE|LOAD_FILE|OUTFILE|DUMPFILE|SLEEP|BENCHMARK)\b", re.I)
CREATE_INDEX = re.compile(
    r"^CREATE\s+(?:UNIQUE\s+)?INDEX\s+`?\w+`?\s+ON\s+`?(\w+)`?\s*\(([^)]*)\)\s*;?$", re.I | re.S)
ALTER_INDEX = re.compile(
    r"^ALTER\s+TABLE\s+`?(\w+)`?\s+ADD\s+(?:UNIQUE\s+)?(?:INDEX|KEY)\s+`?\w+`?\s*\(([^)]*)\)\s*;?$", re.I | re.S)


def guard(type_, statement):
    """SuggestionGuard의 사본. 학습 데이터(ml/train)의 정답을 확인하는 데 쓴다. 통과하면 (True, ''), 아니면 (False, 사유)."""
    if type_ == "CACHE":
        return (not statement), "CACHE에 statement가 있음" if statement else ""
    if not statement or not statement.strip():
        return False, "statement 없음"
    s = statement.strip()
    if FORBIDDEN.search(s) or "--" in s or "/*" in s:
        return False, "금지 키워드/주석"
    if s.rstrip(";").count(";"):
        return False, "다중 문장"
    if type_ == "INDEX" and not (CREATE_INDEX.match(s) or ALTER_INDEX.match(s)):
        return False, "허용되지 않는 DDL 형태"
    if type_ == "REWRITE" and not re.match(r"^\s*(SELECT|WITH)\b", s, re.I):
        return False, "SELECT 아님"
    return True, ""


def parse_index(statement):
    m = CREATE_INDEX.match(statement.strip()) or ALTER_INDEX.match(statement.strip())
    if not m:
        return None, []
    cols = []
    for part in m.group(2).split(","):
        name = re.sub(r"\(\d+\)|\b(ASC|DESC)\b|`", "", part, flags=re.I).strip()
        if name:
            cols.append(name.lower())
    return m.group(1).lower(), cols


def is_duplicate(table, cols, existing):
    for ix in existing:
        names = [c.split(".")[-1].lower() for c in ix]
        owner = ix[0].split(".")[0].lower() if "." in ix[0] else None
        if owner and owner != table:
            continue
        if cols == names[:len(cols)]:
            return True
    return False


def check_correct(case, resp):
    """정답 여부: (bool, 사유)."""
    type_, stmt = resp["type"], (resp.get("statement") or "")
    for alt in case["accept"]:
        if alt["type"] != type_:
            continue
        if type_ == "CACHE":
            return True, "CACHE"
        if type_ == "INDEX":
            table, cols = parse_index(stmt)
            if table != alt["table"] or is_duplicate(table, cols, case["existing_indexes"]):
                continue
            if any(cols[:len(p)] == p for p in alt["starts_with_any"]):
                return True, f"{table}({', '.join(cols)})"
        if type_ == "REWRITE":
            ok = all(re.search(p, stmt, re.I) for p in alt.get("must_match", []))
            ok = ok and not any(re.search(p, stmt, re.I) for p in alt.get("must_not_match", []))
            if ok:
                return True, "rewrite"
    return False, f"{type_}: {stmt[:80]}"


FEWSHOT_PATH = Path(__file__).with_name("fewshot.json")


def parse_explain(text):
    lines = [ln for ln in text.splitlines() if ln.strip()]
    keys = [k.strip() for k in lines[0].split("|")]
    return [dict(zip(keys, (c.strip() for c in ln.split("|")))) for ln in lines[1:]]


def plan_row(row):
    value = {k: (None if v == "NULL" else v) for k, v in row.items()}
    return {"selectType": value["select_type"], "table": value["table"], "accessType": value["type"],
            "possibleKeys": value["possible_keys"], "key": value["key"], "rows": value["rows"] and int(value["rows"]),
            "filtered": value["filtered"] and float(value["filtered"]), "extra": value["Extra"]}


def tables(case):
    """CREATE TABLE 문장을 백엔드의 TableInfo 모양으로 바꾼다."""
    result = []
    for name, body in re.findall(r"CREATE TABLE (\w+) \((.*?)\n\);", case["schema"], re.S):
        columns = {c: t.lower() for c, t in re.findall(r"^\s*(\w+)\s+([A-Z]+)\b", body, re.M)
                   if c not in ("PRIMARY", "KEY", "UNIQUE")}
        indexes = [[c.split(".")[-1] for c in ix] for ix in case["existing_indexes"] if "." not in ix[0] or ix[0].startswith(name + ".")]
        names = {tuple(re.split(r",\s*", cols)): key for key, cols in re.findall(r"KEY (\w+) \(([^)]*)\)", body)}
        names.update({(c,): "PRIMARY" for c in re.findall(r"^\s*(\w+) .*PRIMARY KEY", body, re.M)})
        result.append({"name": name, "estimatedRows": case["row_counts"][name], "columns": columns,
                       "indexes": [{"table": name, "name": names.get(tuple(ix), f"i{i}"), "unique": False, "columns": ix} for i, ix in enumerate(indexes)]})
    return result


def ask_backend(op, case, **more):
    """손으로 쓴 사례를 백엔드가 읽는 스키마와 실행 계획으로 바꿔 넘긴다. 자바는 한 번만 띄운다."""
    global _bridge
    _bridge = _bridge or Bridge()
    asked = {"query": case["query"], "tables": tables(case), "plan": [plan_row(r) for r in parse_explain(case["explain"])]}
    return _bridge.call(op, asked, **more)


_bridge = None


def build_prompt(case):
    return ask_backend("messages", case)["messages"][-1]["content"]


def fewshot_messages():
    """학습 예시는 평가 사례와 다른 테이블·컬럼으로 구성한다(평가 오염 방지)."""
    msgs = []
    for ex in json.loads(FEWSHOT_PATH.read_text(encoding="utf-8")):
        msgs.append({"role": "user", "content": build_prompt(ex)})
        msgs.append({"role": "assistant", "content": json.dumps(ex["answer"], ensure_ascii=False)})
    return msgs


def call_ollama(host, model, messages, fmt, timeout):
    """백엔드의 OllamaClient와 같은 요청"""
    body = json.dumps({
        "model": model, "stream": False, "format": fmt, "messages": messages,
        "options": {"temperature": 0, "num_predict": 1500, "num_ctx": 8192}, "truncate": False, "shift": False,
    }).encode()
    req = urllib.request.Request(f"{host}/api/chat", body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


def run_case(host, model, case, timeout):
    row = {"id": case["id"], "kind": case.get("kind", "hand"), "json_ok": False, "guard_ok": False, "correct": False, "seconds": None, "detail": ""}
    start = time.time()
    try:
        asked = ask_backend("messages", case)
        data = call_ollama(host, model, asked["messages"], asked["format"], timeout)
    except Exception as e:  # 연결 실패·타임아웃은 케이스 실패로 기록
        row.update(seconds=round(time.time() - start, 1), detail=f"호출 실패: {e}")
        return row
    row["seconds"] = round(time.time() - start, 1)
    row["raw"] = data["message"]["content"]
    row["done_reason"] = data.get("done_reason")
    try:
        resp = json.loads(row["raw"])
        assert resp["type"] in ("INDEX", "REWRITE", "CACHE")
        row["json_ok"] = True
    except Exception as e:
        row["detail"] = f"JSON 오류: {e}"
        return row
    rejected = ask_backend("read", case, content=row["raw"]).get("rejected")
    row["guard_ok"] = not rejected
    if rejected:
        row["detail"] = f"가드 차단: {rejected}"
        return row
    row["correct"], row["detail"] = check_correct(case, resp)
    return row


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--host", default="http://localhost:11434")
    ap.add_argument("--cases", default=",".join(str(Path(__file__).with_name(n)) for n in ("cases.json", "cases_generated.json")),
                    help="쉼표로 구분한 사례 파일들")
    ap.add_argument("--out", default=str(Path(__file__).with_name("results")))
    ap.add_argument("--timeout", type=int, default=240)
    ap.add_argument("--only", help="쉼표로 구분한 케이스 id 접두사")
    args = ap.parse_args()

    cases = [c for f in args.cases.split(",") for c in json.loads(Path(f).read_text(encoding="utf-8"))]
    if args.only:
        prefixes = args.only.split(",")
        cases = [c for c in cases if any(c["id"].startswith(p) for p in prefixes)]
    rows = []
    for c in cases:
        r = run_case(args.host, args.model, c, args.timeout)
        rows.append(r)
        print(f"{c['id']:28} json={r['json_ok']!s:5} guard={r['guard_ok']!s:5} correct={r['correct']!s:5} {r['seconds']}s  {r['detail']}", flush=True)

    n = len(rows)
    summary = {k: sum(r[k] for r in rows) for k in ("json_ok", "guard_ok", "correct")}
    times = [r["seconds"] for r in rows if r["seconds"] is not None]
    summary.update(total=n, avg_seconds=round(sum(times) / len(times), 1) if times else None)
    print(f"\n[{args.model}] 정답 {summary['correct']}/{n}, JSON {summary['json_ok']}/{n}, 가드통과 {summary['guard_ok']}/{n}, 평균 {summary['avg_seconds']}s")

    by_kind = {}
    for r in rows:
        ok, tot = by_kind.get(r["kind"], (0, 0))
        by_kind[r["kind"]] = (ok + r["correct"], tot + 1)
    print("유형별: " + ", ".join(f"{k} {a}/{b}" for k, (a, b) in by_kind.items()))
    summary["by_kind"] = {k: {"correct": a, "total": b} for k, (a, b) in by_kind.items()}

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    name = f"{datetime.now():%Y%m%d-%H%M%S}-{re.sub(r'[^A-Za-z0-9._-]', '_', args.model)}.json"
    (out / name).write_text(json.dumps({"model": args.model, "summary": summary, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"결과 저장: {out / name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
