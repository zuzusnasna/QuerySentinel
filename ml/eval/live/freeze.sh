#!/bin/bash
# 지금의 평가 코드와 백엔드 클래스를 사본으로 얼린다. 사용: bash freeze.sh 새폴더
# 이후 측정: QS_BRIDGE_CLASSPATH=새폴더/classpath python 새폴더/live/run_live.py cases_dev.json 이름
set -e
here=$(cd "$(dirname "$0")" && pwd); build=$here/../../../backend/build; out=$1
# 예시의 힌트도 자바가 만들므로, 다시 뽑은 prompt.json까지 빌드에 들어가야 한다
python "$here/bridge.py"; python -I "$here/../export_prompt.py"; python "$here/bridge.py"
mkdir "$out" "$out/live"
cp "$here"/*.py "$here"/*.json "$out/live/"
cp "$here"/../*.py "$here"/../*.json "$out/"
cp -r "$build/classes" "$build/resources" "$out/"
python - "$build/llm-bridge.classpath" "$out" <<'PY'
import re, sys
from pathlib import Path
source, out = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
parts = [re.sub(r"^.*[\\/]backend[\\/]build[\\/](classes|resources)", lambda m: str(out / m.group(1)), p) for p in source.read_text(encoding="utf-8").split(";")]
(out / "classpath").write_text(";".join(parts), encoding="utf-8")
PY
