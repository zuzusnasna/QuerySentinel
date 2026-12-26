#!/bin/sh
# 백업으로 도구 DB를 되돌린다. 사용법:
#   sh docker/restore.sh --check <백업.sql.gz>  임시 DB에 넣어 보고 테이블별 행 수를 보여준 뒤 지운다(원본은 그대로)
#   sh docker/restore.sh --yes <백업.sql.gz>    도구 DB를 지우고 백업 내용으로 바꾼다
set -eu
. "$(dirname "$0")/compose-env.sh"
mode=${1:-} file=${2:-}
case $mode in --check | --yes) ;; *) echo "사용법: $0 --check|--yes <백업.sql.gz>" >&2; exit 2 ;; esac
# 손상되거나 잘린 파일로 DB를 지우지 않게 먼저 끝까지 읽어 본다
gzip -t "$file"
gzip -dc "$file" | tail -n 1 | grep -q '^-- Dump completed' || { echo "끝까지 저장되지 않은 백업입니다." >&2; exit 1; }

require_root

sql() {
	docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot "$@"' mysql "$@"
}

if [ "$mode" = --check ]; then
	db=querysentinel_restore_check
	trap 'sql -e "DROP DATABASE IF EXISTS $db"' EXIT
else
	db=querysentinel
	# 이 compose 밖에서 띄운 백엔드는 알 수 없으니 직접 꺼야 한다
	if [ -n "$(docker compose --profile app ps -q --status running app)" ]; then
		echo "app을 먼저 멈추세요: docker compose -f docker/docker-compose.yml --profile app stop app" >&2
		exit 1
	fi
fi
sql -e "DROP DATABASE IF EXISTS $db; CREATE DATABASE $db"
gzip -dc "$file" | sql "$db"
# 행 수는 information_schema의 추정치가 아니라 직접 센다
tables=$(sql -N -e "SHOW TABLES FROM $db")
for table in $(printf %s "$tables" | tr -d '\r'); do
	printf '%s\t%s\n' "$table" "$(sql -N -e "SELECT COUNT(*) FROM $db.$table" | tr -d '\r')"
done
echo "복구 확인 완료: $db"
