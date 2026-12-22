#!/bin/sh
# 샌드박스 컨테이너 안에서 sample 스키마에 SQL 파일을 적용한다.
# 사용법: docker exec querysentinel-sandbox-mysql sh /sample-app/apply.sh drop-index
set -eu
case "${1:-}" in
  drop-index|restore-index) ;;
  *) echo "usage: apply.sh drop-index|restore-index" >&2; exit 1 ;;
esac
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot sample < "/sample-app/$1.sql"
echo "$1 applied"
