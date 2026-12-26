#!/bin/sh
# 도구 DB를 gzip 덤프로 저장한다. 사용법: sh docker/backup.sh [저장 폴더(기본 backups)]
set -eu
. "$(dirname "$0")/compose-env.sh"
out=${1:-"$root/backups"}
require_root
umask 077 # 계정의 비밀번호 해시와 저장한 쿼리가 들어 있다
mkdir -p "$out"
file="$out/querysentinel-$(date +%Y%m%d-%H%M%S).sql"
trap 'rm -f "$file" "$file.gz"' EXIT
# 파이프를 쓰지 않아야 mysqldump의 실패가 종료 코드로 남는다
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --routines --triggers --no-tablespaces "$MYSQL_DATABASE"' >"$file"
tail -n 1 "$file" | grep -q '^-- Dump completed' || { echo "덤프가 끝까지 나오지 않았습니다." >&2; exit 1; }
gzip "$file"
trap - EXIT
echo "$file.gz"
