"""diag7.json(지금 코드의 진단, DIAG로 바꾼다)의 DDL 항목과 사람이 낸 판정을 임시 DB에서 인덱스 전후로 잰다. 결과는 results.json, results.md."""
import json, os, re, statistics, subprocess, sys

RUNS = 6  # 첫 번은 캐시를 데우는 용도로 버린다


def psql(sql):
    r = subprocess.run(["docker", "exec", "-i", os.environ.get("QS_BENCH", "qs-pair-bench"), "psql", "-U", "postgres", "-d", "bench", "-tAq", "-v", "ON_ERROR_STOP=1"],
                       input=sql, capture_output=True, text=True, encoding="utf-8")
    if r.returncode:
        raise RuntimeError(r.stderr.strip()[:400])
    return r.stdout


def pick(spec, n=1, where="true"):
    """실제 데이터에서 값을 고른다. 테이블 중간쯤의 행을 쓴다."""
    table, column = spec.split(".")
    rows = psql(f"""select quote_literal({column}) from (select {column}, ctid from {table} where {column} is not null and {where}
        offset (select greatest(reltuples::bigint / 40, 0) from pg_class where oid='{table}'::regclass) limit {n * 3}) s limit {n}""").split("\n")
    rows = [x for x in rows if x]
    if not rows:  # 조건에 맞는 행이 적으면 앞에서부터
        rows = [x for x in psql(f"select quote_literal({column}) from {table} where {column} is not null and {where} limit {n}").split("\n") if x]
    if not rows:
        raise RuntimeError(f"값이 없음: {spec} where {where}")
    return ",".join(rows)


def ago(text):
    return f"now() - interval '{text}'"


NOW = "now()"
D30, D29 = ago("30 days"), ago("29 days")

# 항목 번호 → 쿼리의 ? 순서대로 넣을 값. '@t.c'는 값 하나, '@@t.c'는 20개, 튜플은 (스펙, 개수, 조건)
V = {
    1: ["@task_questions.task_id", ("task_questions.stage", 1, "true")],
    2: [D30, D29],
    3: [ago("5 minutes"), NOW, NOW],
    4: [("tasks.base_task_id", 1, "true")],
    5: ["'SCORING'"],
    9: [], 10: ["'CONFIRMING'", ago("10 minutes"), "100", "0"], 11: [], 12: ["'prompt-3'"],
    13: ["@question_choices.question_id"], 14: ["@@tasks.parent_task_id"], 16: [NOW],
    17: ["'FOLLOWUP'", ago("10 minutes")], 18: [D30, D29], 19: ["@@attempts.forked_from_checkpoint_id"], 20: [],
    21: [D30, NOW], 23: [("company_invites.email", 1, "accepted_at is null")], 24: [ago("1 hour")], 25: [D30, D29], 26: [D30, D29],
    27: ["@credit_purchases.user_id", "20", "0"], 28: ["'REFUNDING'", ago("10 minutes"), "100", "0"],
    29: ["@proctor_event_frames.session_id"], 30: ["1"], 31: [("scoring_batches.attempt_id", 1, "status = 'WAITING'"), "'WAITING'"],
    33: ["@task_files.path"], 34: ["@task_questions.task_id", "'SOLVE'"], 35: ["'LIVE'", "'OPEN'"],
    36: ["@attempts.task_id"], 37: ["@exam_session_tasks.task_id"], 38: [D30, D29], 39: [D30, D29], 40: ["'DONE'"],
    41: ["@exam_participants.session_id"], 42: ["@exam_audit_logs.session_id", "20", "0"], 43: [ago("180 days")], 44: [],
    45: ["@scorings.attempt_id", "'DONE'"], 46: ["@attempt_events.attempt_id"], 47: ["@attempt_events.attempt_id", "'RUN'"],
    48: ["@attempt_report_history.attempt_id"], 49: ["@attempts.user_id", "'SELF'"], 50: ["@attempts.participant_id"],
    51: ["@users.company_id"], 52: ["@users.company_id"], 53: ["@user_consents.user_id"], 54: ["@company_inquiry_members.inquiry_id"],
    55: ["@exam_participants.session_id"], 56: ["@env_check_photos.participant_id"], 57: ["@exam_audit_logs.company_id", "20", "0"],
    58: ["@exam_sessions.company_id"], 59: ["@proctor_event_frames.session_id"], 60: ["@proctor_event_frames.event_id"],
    61: ["@proctor_stream_packs.session_id"], 62: ["@notifications.user_id"], 63: ["@push_subscriptions.user_id"],
    64: ["@rating_events.user_id"], 65: ["3"], 66: ["@short_answer_keys.question_id"], 67: ["@task_files.task_id", "'PUBLIC'"],
    68: ["'prod'", "'QUEUED','RUNNING'", ago("1 day")], 69: ["@task_gen_jobs.batch_id"],
    72: [D30, D29], 73: [("scorings.attempt_id", 20, "started_at > now() - interval '20 days'"), D30], 74: ["@@attempts.user_id"], 75: [("users.company_id", 1, "role in ('MANAGER','PROCTOR') and member_status = 'ACTIVE' and deleted_at is null")],
    77: [ago("5 minutes"), NOW, NOW], 78: [NOW, "now() + interval '1 day'", "0"], 80: [NOW, ago("1 day")],
    81: ["@@exam_participants.session_id", "'NO_FACE','MULTI_FACE','PHONE_MOVED'"], 82: [NOW], 84: [NOW],
    85: ["@@scorings.attempt_id", "'DONE'"], 86: ["@task_files.task_id"], 87: [("task_gen_calls.job_id", 1, "status = 'PENDING'"), "'PENDING'"],
    88: ["@@task_gen_jobs.id"],
}
# 쿼리 없이 외래 키만 보고 낸 항목은 그 컬럼으로 찾는 조회(참조하는 행을 지울 때의 검사와 같은 모양)로 잰다
FK = {90: "season_results.user_id", 91: "company_inquiries.company_id", 92: "task_issue_reports.user_id", 93: "chat_attachments.task_file_id",
      95: "company_invites.company_id", 96: "task_stars.attempt_id", 100: "judge_verdicts.judge_call_id", 101: "scoring_batches.scoring_id",
      102: "question_sources.task_file_id"}


A, U = "@attempts.task_id", "@attempts.user_id"
# 예전 진단에 없던 쿼리: (쿼리 앞부분, 조건에 있는 글자) → 값
NEW = {
    ("select a.user_id as userId, a.attempt_id as attemptId", "r.updated_at >= ?"): [A, A, D30, NOW],
    ("select a.mode as mode, a.task_id as taskId", "a.started_at >= ?"): [D30, D29],
    ("select a.attempt_id as id, a.user_id as userId", "a.forked_from_checkpoint_id is null"): [],
    ("select a.mode as mode, t.model as model", "t.created_at >= ?"): [D30, D29],
    ("select e.* from proctor_events e where e.received_at >= ?", "server_vision"): [ago("1 day"), "'NO_FACE','MULTI_FACE','PHONE_MOVED'"],
    ("select j.model as model", "s.started_at >= ?"): [D30, D29],
    ("select a.user_id as userId, r.report as report", "a.user_id in (?)"): ["@@attempts.user_id"],
    ("select u.user_id as userId, u.mmr as mmr", "a.member_status"): [],
    ("select a.attempt_id from attempts a where a.user_id = ?", "asked.task_id = ?"): [U, A],
}


def specs_for(sql, old):
    if sql in old:
        return old[sql]
    return next((v for (start, part), v in NEW.items() if sql.startswith(start) and part in sql), None)


def value(spec):
    if isinstance(spec, tuple):
        return pick(*spec)
    if spec.startswith("@@"):
        return pick(spec[2:], 20)
    return pick(spec[1:]) if spec.startswith("@") else spec


def bind(sql, specs):
    parts = sql.split("?")
    assert len(parts) == len(specs) + 1, f"? {len(parts) - 1}개, 값 {len(specs)}개"
    return "".join(p + (value(specs[i]) if i < len(specs) else "") for i, p in enumerate(parts))


def walk(node):
    yield node
    for child in node.get("Plans", []):
        yield from walk(child)


def summarize(plans):
    plans = plans[1:]
    root = plans[-1][0]["Plan"]
    return {"ms": statistics.median(p[0]["Execution Time"] for p in plans),
            "blocks": root.get("Shared Hit Blocks", 0) + root.get("Shared Read Blocks", 0),
            "rows": root["Actual Rows"],
            "indexes": sorted({n["Index Name"] for n in walk(root) if "Index Name" in n}),
            "nodes": [n["Node Type"] for n in walk(root)][:4]}


def measure(query, ddl):
    name = re.search(r'INDEX\s+"?(\w+)"?', ddl, re.I)[1][:63]
    one = f"explain (analyze, buffers, format json) {query};\n\\echo ~~~\n"
    out = psql(f"set jit = off;\n{one * RUNS}begin;\n{ddl};\n{one * RUNS}select pg_relation_size('{name}');\nrollback;\n")
    *texts, size = out.split("~~~")
    plans = [json.loads(x) for x in texts]
    before, after = summarize(plans[:RUNS]), summarize(plans[RUNS:])
    after["index_bytes"] = int(size)
    after["used"] = name in after["indexes"]
    return before, after


def verdict(before, after):
    if not after["used"]:
        return "없음(새 인덱스 안 씀)"
    # 1ms가 안 되는 시간 비율은 잡음이라 블록 수로만 본다
    speed = before["ms"] / max(after["ms"], 0.001) if before["ms"] >= 1 else 1
    blocks = before["blocks"] / max(after["blocks"], 1)
    if max(speed, blocks) < 1.3:
        return "없음(써도 안 줄어듦)"
    # 2배 넘게 줄었어도 아낀 시간이 1ms 미만이면 따로 적는다
    if max(speed, blocks) >= 2:
        return "있음" if before["ms"] - after["ms"] >= 1 else "있음(절대값 1ms 미만)"
    return "작음(1.3~2배)"


def main():
    previous = json.load(open("diag5.json", encoding="utf-8"))["report"]["findings"]
    old = {previous[i - 1]["places"][0]["sql"]: v for i, v in V.items() if previous[i - 1]["places"]}
    findings = json.load(open(os.environ.get("DIAG", "diag7.json"), encoding="utf-8"))["report"]["findings"]
    jobs = []
    for i, f in enumerate(findings, 1):
        if not f.get("ddl") or f["ddl"].startswith("DROP"):
            continue
        if f["code"] == "REFERENCE_WITHOUT_INDEX":
            table, column = f["table"], re.search(r'\("?(\w+)', f["ddl"].split(" ON ")[1])[1]
            jobs.append((str(i), table, f["ddl"], f"select * from {table} where {column} = ?", [f"@{table}.{column}"]))
        else:
            sql = f["places"][0]["sql"] if f["places"] else None
            jobs.append((str(i), f["table"], f["ddl"], sql, specs_for(sql, old) if sql else None))
    jobs += [
        ("J1", "users", "create index j_users_lower_email on users (lower(email))",
         "select a.* from users a where lower(a.email) in (?) order by a.user_id", ["@@users.email"]),
        ("J2", "company_invites", "create index j_invites_lower_email on company_invites (lower(email))",
         "select i.* from company_invites i where lower(i.email) = lower(?) and i.accepted_at is null", [("company_invites.email", 1, "accepted_at is null")]),
        ("J3a", "attempts", "create index j_attempts_open on attempts (status, attempt_id) where status <> 'DONE'",
         "select a.attempt_id from attempts a where a.status = ? order by a.attempt_id", ["'SCORING'"]),
        ("J3b", "attempts", "create index j_attempts_open on attempts (status, attempt_id) where status <> 'DONE'",
         "select a.attempt_id from attempts a where a.status = ? and (a.followups_done_at is null or a.followups_done_at < ?)", ["'FOLLOWUP'", ago("10 minutes")]),
        ("J4", "proctor_events", "create index j_events_received_at on proctor_events (received_at)",
         "select e.* from proctor_events e where e.received_at >= ? and e.type in (?) and not exists (select 1 from proctor_event_frames f "
         "where f.event_id = e.proctor_event_id) order by e.received_at", [ago("1 day"), "'NO_FACE','MULTI_FACE','PHONE_MOVED'"]),
        ("J5", "company_invites", "create index j_invites_company on company_invites (company_id)",
         "select * from company_invites where company_id = ?", ["@company_invites.company_id"]),
        ("J6", "exam_participants", "create index j_participants_last_seen on exam_participants (last_seen_at)",
         previous[76]["places"][0]["sql"], [ago("5 minutes"), NOW, NOW]),
    ]
    only = set(sys.argv[1:])
    results = []
    for key, table, ddl, sql, specs in jobs:
        if only and key not in only:
            continue
        row = {"id": key, "table": table, "ddl": ddl}
        try:
            if sql is None or specs is None:
                raise RuntimeError("쿼리나 값 정의가 없음")
            row["query"] = bind(sql, specs)
            row["before"], row["after"] = measure(row["query"], ddl)
            row["verdict"] = verdict(row["before"], row["after"])
        except (RuntimeError, AssertionError) as e:
            row["verdict"] = "미측정: " + str(e).splitlines()[0][:150]
        results.append(row)
        b, a = row.get("before"), row.get("after")
        print(key, row["verdict"], f'{b["ms"]:.2f}->{a["ms"]:.2f}ms {b["blocks"]}->{a["blocks"]} rows={b["rows"]}' if b else "", flush=True)
    if only:
        return
    json.dump(results, open("results.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    lines = ["| 번호 | 테이블 | 새 인덱스 컬럼 | 결과 행 | 시간(ms) 전→후 | 블록 전→후 | 인덱스 크기 | 판정 |", "|---|---|---|---|---|---|---|---|"]
    for r in results:
        cols = r["ddl"][r["ddl"].index("(") :].replace('"', "").replace("|", "/")
        b, a = r.get("before"), r.get("after")
        nums = f'{b["rows"]:g} | {b["ms"]:.2f} → {a["ms"]:.2f} | {b["blocks"]} → {a["blocks"]}' if b else "- | - | -"
        size = f'{a["index_bytes"] / 1048576:.1f}MB' if a else "-"
        lines.append(f'| {r["id"]} | {r["table"]} | `{cols}` | {nums} | {size} | {r["verdict"]} |')
    open("results.md", "w", encoding="utf-8").write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
