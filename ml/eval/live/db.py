"""임시 MySQL 8.4 컨테이너에 붙어 실제로 재는 도구. 사용자의 querysentinel-* 컨테이너는 쓰지 않는다."""
import hashlib
import io
import os
import re
import subprocess
import sys

CONTAINER = os.environ.get("QS_EVAL_MYSQL", "qs-eval-mysql")
MARK = "@@end@@"
TIMEOUT_MS = 30000
USED_MS = 2500  # 느린 쿼리는 합계가 이만큼 되면 더 반복하지 않는다


class SqlError(Exception):
    pass


class Session:
    """mysql 클라이언트 하나를 열어 두고 문장을 차례로 보낸다. 같은 연결이라 상태 변수를 쓸 수 있다."""

    def __init__(self, schema=None):
        self.p = subprocess.Popen(
            ["docker", "exec", "-i", CONTAINER, "sh", "-c",
             "exec env MYSQL_PWD=eval mysql -uroot --default-character-set=utf8mb4 --batch --raw --force --unbuffered --column-names 2>&1"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.to = io.TextIOWrapper(self.p.stdin, encoding="utf-8", newline="\n")
        self.out = io.TextIOWrapper(self.p.stdout, encoding="utf-8", errors="replace", newline="\n")
        self.run(f"SET SESSION max_execution_time={TIMEOUT_MS}, information_schema_stats_expiry=0")
        if schema:
            self.run(f"USE {schema}")

    def raw(self, sql):
        self.to.write(f"{sql.strip().rstrip(';')};\nSELECT '{MARK}' AS 'mark';\n")
        self.to.flush()
        lines = []
        for line in self.out:
            line = line.rstrip("\n")
            if line == MARK:
                lines.pop()  # 끝 표시의 열 이름
                break
            lines.append(line)
        else:
            raise SqlError("MySQL 클라이언트가 끊겼습니다: " + " ".join(lines[-3:]))
        error = next((x for x in lines if re.match(r"ERROR \d+ \(", x)), None)
        if error:
            raise SqlError(error)
        return lines

    def run(self, sql):
        lines = self.raw(sql)
        return [x.split("\t") for x in lines[1:]]

    def table(self, sql):
        lines = self.raw(sql)
        head = lines[0].split("\t") if lines else []
        return [dict(zip(head, x.split("\t"))) for x in lines[1:]]

    def close(self):
        self.to.close()
        self.p.wait(timeout=30)


def connect(domain):
    """pg_로 시작하는 도메인은 PostgreSQL이다."""
    if domain.startswith("pg_"):
        from pg import PgSession
        return PgSession("live_" + domain)
    return Session("live_" + domain)


def fingerprint(rows):
    """(행 수, 순서 무관 해시, 순서 포함 해시)"""
    each = [hashlib.sha256("\x1f".join(r).encode()).hexdigest() for r in rows]
    return [len(rows), hashlib.sha256("".join(sorted(each)).encode()).hexdigest()[:16],
            hashlib.sha256("".join(each).encode()).hexdigest()[:16]]


def handler_reads(s):
    return sum(int(v) for _, v in s.run("SHOW SESSION STATUS LIKE 'Handler_read%'"))


def measure(s, sql, samples=5):
    """시간은 performance_schema의 값(ms) 중 최솟값과 중앙값, 읽은 행은 Handler_read 합계(임시 테이블 포함)"""
    if not isinstance(s, Session):
        return s.measure(sql, samples)
    rows = s.run(sql)
    # FLUSH STATUS는 동시에 재는 다른 연결의 값까지 지우므로 차이로 센다. 상태를 읽는 것 자체가 늘리는 양은 뺀다
    first = handler_reads(s)
    overhead = handler_reads(s) - first
    times = []
    while len(times) < samples and (not times or sum(times) < USED_MS):
        start = handler_reads(s)
        s.run(sql)
        reads = handler_reads(s) - start - overhead
        t = s.run("SELECT TIMER_WAIT/1e9, ROWS_EXAMINED FROM performance_schema.events_statements_history WHERE THREAD_ID=PS_CURRENT_THREAD_ID() "
                  "AND EVENT_NAME='statement/sql/select' AND SQL_TEXT NOT LIKE '%@@end@@%' ORDER BY EVENT_ID DESC LIMIT 1")
        times.append(float(t[0][0]))
    times.sort()
    return {"ms": round(times[len(times) // 2], 2), "min_ms": round(times[0], 2), "max_ms": round(times[-1], 2), "reads": reads,
            "examined": int(t[0][1]), "rows": len(rows), "result": fingerprint(rows)}


def explain(s, sql):
    if not isinstance(s, Session):
        return s.measure(sql, 1)["plan"]
    null = lambda v: None if v == "NULL" else v  # noqa: E731
    return [{"selectType": r["select_type"], "table": null(r["table"]), "accessType": null(r["type"]), "possibleKeys": null(r["possible_keys"]),
             "key": null(r["key"]), "rows": None if r["rows"] == "NULL" else int(r["rows"]),
             "filtered": None if r["filtered"] == "NULL" else float(r["filtered"]), "extra": null(r["Extra"])}
            for r in s.table("EXPLAIN FORMAT=TRADITIONAL " + sql)]


def tables_of(sql, names):
    return sorted(t for t in names if re.search(rf"\b{t}\b", sql, re.I))


def read_tables(s, schema, names):
    """백엔드 SchemaReader가 읽는 것과 같은 정보"""
    if not isinstance(s, Session):
        return s.tables("SELECT 1 FROM " + ", ".join(names))
    out = []
    for t in names:
        rows = s.run(f"SELECT TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA='{schema}' AND TABLE_NAME='{t}'")[0][0]
        cols = s.run(f"SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='{schema}' AND TABLE_NAME='{t}' ORDER BY ORDINAL_POSITION")
        index = {}
        for name, non_unique, col, sub, order in s.run(
                "SELECT INDEX_NAME, NON_UNIQUE, COLUMN_NAME, SUB_PART, COLLATION FROM information_schema.STATISTICS WHERE INDEX_TYPE='BTREE' AND IS_VISIBLE='YES' "
                f"AND TABLE_SCHEMA='{schema}' AND TABLE_NAME='{t}' ORDER BY INDEX_NAME, SEQ_IN_INDEX"):
            ix = index.setdefault(name, {"table": t, "name": name, "unique": non_unique == "0", "columns": []})
            ix["columns"].append(col.lower() + ("" if sub == "NULL" else f"({sub})") + (" DESC" if order == "D" else ""))
        generated = {c.lower(): e for c, e in s.run(f"SELECT COLUMN_NAME, GENERATION_EXPRESSION FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='{schema}' AND TABLE_NAME='{t}' AND GENERATION_EXPRESSION <> ''")}
        ignoring = [c.lower() for (c,) in s.run(f"SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='{schema}' AND TABLE_NAME='{t}' AND RIGHT(COLLATION_NAME, 3) = '_ci'")]
        out.append({"name": t, "ignoringCase": ignoring, "generated": generated, "estimatedRows": int(rows), "columns": {c.lower(): d.lower() for c, d in cols}, "indexes": list(index.values())})
    return out


def load(names):
    """도메인을 새로 만든다. seq는 숫자 표만 만든다."""
    from domains import DOMAINS, SEQ
    s = Session()
    for name in names:
        if name == "seq":
            for q in filter(str.strip, SEQ.split(";")):
                s.raw(q)
            continue
        s.raw(f"DROP DATABASE IF EXISTS live_{name}")
        s.raw(f"CREATE DATABASE live_{name}")
        s.raw(f"USE live_{name}")
        for q in DOMAINS[name]:
            s.raw(q)
        for t in re.findall(r"CREATE TABLE (\w+)", " ".join(DOMAINS[name])):
            s.raw(f"ANALYZE TABLE {t}")
            print(name, t, s.run(f"SELECT COUNT(*) FROM {t}")[0][0], flush=True)
    s.close()


if __name__ == "__main__":
    load(sys.argv[1:])
