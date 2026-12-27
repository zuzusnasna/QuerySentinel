"""백엔드 코드(LlmBridge)로 질문을 만들고 답을 읽는다. 자바를 고친 뒤에는 `python bridge.py`로 다시 빌드한다."""
import json
import os
import subprocess
import sys
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[3] / "backend"
# 측정하는 동안 자바를 고칠 수 있게, 얼려 둔 사본의 클래스 경로를 줄 수 있다(freeze.sh)
CLASSPATH = Path(os.environ.get("QS_BRIDGE_CLASSPATH") or BACKEND / "build" / "llm-bridge.classpath")
INIT = "allprojects { tasks.register('llmBridgeClasspath') { dependsOn 'testClasses'; doLast { println sourceSets.test.runtimeClasspath.asPath } } }"


def build():
    init = BACKEND / "build" / "llm-bridge.gradle"
    init.parent.mkdir(exist_ok=True)
    init.write_text(INIT, encoding="utf-8")
    gradle = str(BACKEND / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    r = subprocess.run([gradle, "-q", "-I", str(init), "llmBridgeClasspath"], cwd=BACKEND, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode:
        sys.exit(r.stdout + r.stderr)
    CLASSPATH.write_text(r.stdout.strip().splitlines()[-1], encoding="utf-8")


class Bridge:
    def __init__(self):
        if not CLASSPATH.exists():
            build()
        # 클래스 경로가 Windows의 명령줄 길이 제한을 넘어 인자 파일로 넘긴다
        args = CLASSPATH.with_suffix(".args")
        args.write_text('-cp "%s"' % CLASSPATH.read_text(encoding="utf-8").replace("\\", "/"), encoding="utf-8")
        self.p = subprocess.Popen(["java", "-Dfile.encoding=UTF-8", f"@{args}", "com.querysentinel.advisor.LlmBridge"],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, encoding="utf-8")

    def call(self, op, case, **more):
        engine = "POSTGRES" if case.get("domain", "").startswith("pg_") else "MYSQL"
        self.p.stdin.write(json.dumps({"op": op, "engine": engine, "sql": case["query"], "tables": case["tables"], "plan": case["plan"], **more}, ensure_ascii=False) + "\n")
        self.p.stdin.flush()
        line = self.p.stdout.readline()
        result = json.loads(line) if line else {"error": "브리지가 끝났습니다"}
        if "error" in result:
            raise RuntimeError(result["error"])
        return result

    def close(self):
        self.p.stdin.close()
        self.p.wait(timeout=30)


if __name__ == "__main__":
    build()
    print("빌드 완료")
