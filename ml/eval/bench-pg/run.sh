#!/usr/bin/env bash
# 새 컨테이너에 pAIr 마이그레이션과 가짜 데이터를 넣고 판정을 잰다. 디스크 약 8GB, 10분 안팎.
# 쓰는 법: PAIR=/c/dev/pAIr/pAIr-back QS_BENCH=qs-pair-bench bash run.sh
set -euo pipefail
cd "$(dirname "$0")"
: "${PAIR:?pAIr-back 폴더 경로를 PAIR에 넣으세요}"
export QS_BENCH="${QS_BENCH:-qs-pair-bench}"
db() { docker exec -i "$QS_BENCH" psql -U postgres -d bench -q -v ON_ERROR_STOP=1 "$@"; }

# 이름이 이미 있으면 여기서 멈춘다. 기존 컨테이너는 지우지 않는다
docker run -d --name "$QS_BENCH" --shm-size=1g -e POSTGRES_PASSWORD=bench -e POSTGRES_DB=bench pgvector/pgvector:pg16 >/dev/null
until docker exec "$QS_BENCH" pg_isready -h 127.0.0.1 -U postgres -d bench >/dev/null 2>&1; do sleep 2; done
for file in $(ls "$PAIR"/backend/src/main/resources/db/migration/V*.sql | sort -V); do db < "$file" >/dev/null; done
python gen.py
db < fix.sql
python measure.py
