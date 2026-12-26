"""PostgreSQL 실측 도구. 임시 컨테이너 qs-eval-pg에 붙고, 읽고 재는 일은 백엔드 코드(PostgresBridge)가 한다.

준비: docker run -d --name qs-eval-pg -p 127.0.0.1:5498:5432 -e POSTGRES_PASSWORD=eval -e POSTGRES_DB=eval postgres:17.6 postgres \\
        -c shared_buffers=1GB -c max_wal_size=4GB -c synchronous_commit=off -c timezone=Asia/Seoul -c work_mem=16MB
      python pg.py shop fleet desk clinic     (db.py로 만든 같은 이름의 MySQL 데이터를 그대로 옮긴다)
"""
import os
import re
import subprocess
import sys

from bridge import Bridge

CONTAINER = os.environ.get("QS_EVAL_PG", "qs-eval-pg")
PORT = os.environ.get("QS_EVAL_PG_PORT", "5498")
CONNECTION = {"url": f"jdbc:postgresql://127.0.0.1:{PORT}/eval", "password": "eval"}
BOOLEANS = ("active", "flagged")
ZONED = {("pings", "recorded_at"), ("ticket_events", "created_at")}  # 나머지 시각은 시간대 없는 timestamp다


class PgSession:
    """db.Session과 같은 메서드. 이름은 schema 안에서만 찾는다."""

    def __init__(self, schema):
        self.schema, self.bridge = schema, Bridge()

    def call(self, op, sql="SELECT 1 FROM x", **more):
        from db import SqlError
        case = {"query": sql, "tables": [], "plan": [], "domain": "pg_"}
        r = self.bridge.call(op, case, schema=self.schema, **CONNECTION, **more)
        if "sqlError" in r:
            raise SqlError(r["sqlError"])
        return r

    def run(self, sql):
        sql = re.sub(r"^ANALYZE TABLE (\S+)$", r"VACUUM (ANALYZE) \1", re.sub(r"^DROP INDEX (\S+) ON \S+$", r"DROP INDEX \1", sql.strip()))
        return self.call("pgRun", statement=sql)["rows"]

    raw = run

    def measure(self, sql, samples=5):
        return self.call("pgMeasure", sql, samples=samples)

    def tables(self, sql):
        return self.call("pgTables", sql)["tables"]

    def close(self):
        self.bridge.close()


def ddl(create):
    """MySQL의 CREATE TABLE을 PostgreSQL의 문장들로 바꾼다."""
    table = re.match(r"CREATE TABLE (\w+)", create).group(1)
    keys = re.findall(r",\s*(UNIQUE )?KEY (\w+) (\([^)]*\))", create)
    body = re.sub(r",\s*(UNIQUE )?KEY \w+ \([^)]*\)", "", create)
    for old, new in ((r"BIGINT PRIMARY KEY AUTO_INCREMENT", "bigint PRIMARY KEY"), (r"\bJSON\b", "jsonb"), (r"\bDATETIME\b", "timestamp"), (r" CHARACTER SET utf8mb3", ""),
                     (r"->>'\$\.(\w+)'\) VIRTUAL", r"->>'\1') STORED"), (rf"\b({'|'.join(BOOLEANS)}) TINYINT", r"\1 boolean"), (r"\bTINYINT\b", "smallint")):
        body = re.sub(old, new, body)
    for t, column in ZONED:
        if t == table:
            body = body.replace(f"{column} timestamp", f"{column} timestamptz")
    return table, [body] + [f"CREATE {unique}INDEX {name} ON {table} {columns}" for unique, name, columns in keys]


def load(names):
    from db import CONTAINER as MYSQL, Session
    from domains import DOMAINS
    for name in names:
        s, schema = Session(f"live_{name}"), f"live_pg_{name}"
        pg = PgSession("public")
        pg.run(f"DROP SCHEMA IF EXISTS {schema} CASCADE")
        pg.run(f"CREATE SCHEMA {schema}")
        pg.close()
        pg = PgSession(schema)
        for create in (q for q in DOMAINS[name] if q.startswith("CREATE TABLE")):
            table, statements = ddl(create)
            pg.run(statements[0])
            columns = ", ".join(r[0] for r in s.run(f"SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '{table}' "
                                                    "AND GENERATION_EXPRESSION = '' ORDER BY ORDINAL_POSITION"))
            file = f"/var/lib/mysql-files/{schema}_{table}.tsv"
            subprocess.run(["docker", "exec", MYSQL, "rm", "-f", file], check=True)
            s.raw(f"SELECT {columns} INTO OUTFILE '{file}' FROM {table} ORDER BY id")
            source = subprocess.Popen(["docker", "exec", MYSQL, "cat", file], stdout=subprocess.PIPE)
            subprocess.run(["docker", "exec", "-i", CONTAINER, "psql", "-U", "postgres", "-d", "eval", "-q", "-v", "ON_ERROR_STOP=1", "-c", f"COPY {schema}.{table} ({columns}) FROM STDIN"],
                           stdin=source.stdout, check=True)
            subprocess.run(["docker", "exec", MYSQL, "rm", "-f", file], check=True)
            for statement in statements[1:]:
                pg.run(statement)
            pg.run(f"VACUUM (ANALYZE) {table}")
            print(name, table, pg.run(f"SELECT count(*) FROM {table}")[0][0], flush=True)
        pg.close()
        s.close()


if __name__ == "__main__":
    load(sys.argv[1:])
