"""평가한 프롬프트를 백엔드가 쓸 파일로 내보낸다. run_eval.py, hints.py, fewshot.json을 고친 뒤에 다시 실행한다.

사용: python -I ml/eval/export_prompt.py
"""
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
from hints import diagnose, parse_explain  # noqa: E402
from run_eval import LANG_RULES, RESPONSE_SCHEMA, SYSTEM_PROMPT, fewshot_messages  # noqa: E402

BACKEND = HERE.parents[1] / "backend" / "src"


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
        result.append({"name": name, "estimatedRows": case["row_counts"][name], "columns": columns,
                       "indexes": [{"table": name, "name": f"i{i}", "unique": False, "columns": ix} for i, ix in enumerate(indexes)]})
    return result


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    print(path)


def main():
    system = {"role": "system", "content": SYSTEM_PROMPT.replace("{LANG_RULE}", LANG_RULES["ko"])}
    write(BACKEND / "main/resources/llm/prompt.json", {"format": RESPONSE_SCHEMA, "messages": [system] + fewshot_messages()})

    one_per_kind = {}
    for name in ("cases.json", "cases_generated.json", "cases_fresh.json"):
        for case in json.loads((HERE / name).read_text(encoding="utf-8")):
            one_per_kind.setdefault(case.get("kind", case["id"]), case)
    write(BACKEND / "test/resources/llm/hints.json", [
        {"id": c["id"], "query": c["query"], "tables": tables(c), "plan": [plan_row(r) for r in parse_explain(c["explain"])],
         "hints": diagnose(c)} for c in one_per_kind.values()])


if __name__ == "__main__":
    main()
