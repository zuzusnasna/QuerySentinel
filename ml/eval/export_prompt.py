"""시스템 프롬프트와 예시를 백엔드가 읽는 파일로 내보낸다. run_eval.py의 SYSTEM_PROMPT, fewshot.json, 자바의 힌트를 고친 뒤에 다시 실행한다.

사용: python -I ml/eval/live/bridge.py; python -I ml/eval/export_prompt.py; python -I ml/eval/live/bridge.py
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE))
from run_eval import RESPONSE_SCHEMA, SYSTEM_PROMPT, fewshot_messages  # noqa: E402


def main():
    path = HERE.parents[1] / "backend/src/main/resources/llm/prompt.json"
    prompt = {"format": RESPONSE_SCHEMA, "messages": [{"role": "system", "content": SYSTEM_PROMPT}] + fewshot_messages()}
    path.write_text(json.dumps(prompt, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    print(path)


if __name__ == "__main__":
    main()
