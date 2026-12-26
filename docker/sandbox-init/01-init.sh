#!/bin/bash
# 샌드박스 인스턴스를 처음 만들 때 한 번 실행된다.
# - qs_target : 감시 대상 스키마(sample)를 읽기만 한다.
# - qs_sandbox: sample은 읽기만 하고, sandbox_* 임시 스키마에서만 DDL/DML을 할 수 있다.
# 엔트리포인트가 이 파일을 source할 수 있어, 셸 옵션이 새어 나가지 않게 서브셸에서 실행한다.
(
set -euo pipefail

sql_escape() { printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e "s/'/''/g"; }
target_pw=$(sql_escape "$TARGET_MYSQL_PASSWORD")
sandbox_pw=$(sql_escape "$SANDBOX_MYSQL_PASSWORD")

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot <<SQL
CREATE USER IF NOT EXISTS 'qs_target'@'%' IDENTIFIED BY '${target_pw}';
CREATE USER IF NOT EXISTS 'qs_sandbox'@'%' IDENTIFIED BY '${sandbox_pw}';
GRANT SELECT ON sample.* TO 'qs_target'@'%';
GRANT SELECT ON sample.* TO 'qs_sandbox'@'%';
GRANT ALL PRIVILEGES ON \`sandbox\\_%\`.* TO 'qs_sandbox'@'%';
-- 실행 시간과 조회 행 수(ROWS_EXAMINED)를 읽는 데 필요하다
GRANT SELECT ON performance_schema.events_statements_history TO 'qs_target'@'%';
GRANT SELECT ON performance_schema.events_statements_history TO 'qs_sandbox'@'%';
-- DB 진단에서 실제로 실행된 쿼리의 통계를 읽는 데 필요하다. 값은 DB가 ?로 바꿔 둔다
GRANT SELECT ON performance_schema.events_statements_summary_by_digest TO 'qs_target'@'%';
-- 인덱스 점검에서 쓰이지 않는 인덱스를 찾는 데 필요하다
GRANT SELECT ON performance_schema.table_io_waits_summary_by_index_usage TO 'qs_target'@'%';
SQL

for f in schema seed; do
  echo "sample-app: ${f}.sql"
  MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot sample < "/sample-app/${f}.sql"
done
)
