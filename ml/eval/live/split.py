"""확인을 마친 문제를 유형 단위로 개발용과 봉인용으로 나눈다. 갈래마다 씨앗으로 섞어 반씩 나누므로 사람이 고르지 않는다.

사용: python split.py 확인결과폴더 씨앗 개발용.json 봉인용.json
"""
import hashlib
import json
import random
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from bridge import Bridge  # noqa: E402
from db import Session, SqlError  # noqa: E402
from judge import apply_and_measure, helps, is_correct  # noqa: E402


def with_rules(bridge, case):
    """규칙이 먼저 고치는 쿼리는 LLM에 묻지 않는다. 문제마다 실제로 LLM까지 가는지 적어 둔다."""
    s = Session("live_" + case["domain"])
    b = {k: case["before"][k] for k in ("ms", "examined", "rows")}
    count = bridge.call("rules", case, **b)["countSql"]
    try:
        matching = int(s.run(count)[0][0]) if count else None
    except SqlError:
        matching = None
    drafts = [d for d in bridge.call("rules", case, **b, matching=matching)["drafts"] if d["type"] != "CACHE"]
    results = []
    for d in drafts:
        try:
            after = apply_and_measure(s, case, d)
            results.append({**d, "verified": after["same"] and helps(case["before"], after), "correct": is_correct(case, after)})
        except SqlError as e:
            results.append({**d, "verified": False, "correct": False, "error": str(e)})
    s.close()
    return {**case, "rules": results}


def main():
    source, seed, dev, sealed = sys.argv[1:]
    cases = [c for f in sorted(Path(source).glob("*.json")) for c in json.loads(f.read_text(encoding="utf-8"))]
    bridge = Bridge()
    cases = [with_rules(bridge, c) for c in cases]
    bridge.close()
    rng = random.Random(int(seed))
    chosen = set()
    for group in ("index", "rewrite", "none"):
        kinds = sorted({c["kind"] for c in cases if c["group"] == group})
        rng.shuffle(kinds)
        chosen.update(kinds[:len(kinds) // 2])
    for path, keep in ((dev, True), (sealed, False)):
        part = sorted((c for c in cases if (c["kind"] in chosen) == keep), key=lambda c: c["id"])
        text = json.dumps(part, ensure_ascii=False, indent=1) + "\n"
        (Path(__file__).parent / path).write_text(text, encoding="utf-8", newline="\n")
        print(path, len(part), "문제", len({c["kind"] for c in part}), "유형, LLM까지 가는 문제", sum(not c["rules"] for c in part),
              "sha256", hashlib.sha256(text.encode()).hexdigest())
        if keep:
            print("  ", sorted({c["kind"] for c in part}))


if __name__ == "__main__":
    main()
