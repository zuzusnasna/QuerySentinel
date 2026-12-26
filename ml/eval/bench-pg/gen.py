import json, os, re, subprocess, sys

def psql(sql, check=True):
    r = subprocess.run(["docker", "exec", "-i", os.environ.get("QS_BENCH", "qs-pair-bench"), "psql", "-U", "postgres", "-d", "bench", "-tAq", "-v", "ON_ERROR_STOP=1"],
                       input=sql, capture_output=True, text=True, encoding="utf-8")
    if check and r.returncode:
        raise RuntimeError(r.stderr[:600])
    return r.stdout.strip()

def rows(sql):
    return json.loads(psql(f"select coalesce(json_agg(q),'[]') from ({sql}) q"))

cols = rows("""select table_name t, column_name c, data_type d, is_nullable n, character_maximum_length l, is_generated g
  from information_schema.columns where table_schema='public' order by table_name, ordinal_position""")
checks = rows("""select conrelid::regclass::text t, conname n, pg_get_constraintdef(oid) d from pg_constraint where contype='c' and connamespace='public'::regnamespace""")
fks = rows("""select c.conrelid::regclass::text t, a.attname c, c.confrelid::regclass::text p, c.conname n, c.contype
  from pg_constraint c join pg_attribute a on a.attrelid=c.conrelid and a.attnum=c.conkey[1] where c.contype='f' and c.connamespace='public'::regnamespace""")
enums = {}
for k in checks:
    m = re.match(r"CHECK \(\(\(?(\w+)\)?(?:::\w+)? = ANY \(\(?ARRAY\[(.*?)\]", k["d"])
    if m:
        enums[(k["t"], m[1])] = re.findall(r"'([^']*)'", m[2])
# 버리는 임시 DB라 CHECK, FK, 벡터 인덱스를 없애고 넣는다
psql("".join(f'alter table {k["t"]} drop constraint if exists "{k["n"]}";' for k in checks + fks))
psql("drop index if exists idx_document_chunks_embedding;")

BIG = dict.fromkeys("proctor_events proctor_event_frames attempt_events chat_turns notifications".split(), 2_000_000)
BIG |= dict.fromkeys("attempts exam_participants scorings credit_ledger check_results judge_calls judge_verdicts exam_audit_logs attempt_files".split(), 1_000_000)
SMALL = {"companies": 5000, "tasks": 3000, "task_questions": 15000, "question_choices": 60000, "prompt_versions": 500, "service_announcements": 500,
         "proctor_event_types": 0, "shedlock": 0, "flyway_schema_history": 0, "tier_cutoffs": 500, "rubric_items": 200, "rubric_checks": 500,
         "exam_sessions": 50000, "users": 300000, "document_chunks": 1000, "document_pages": 1000}
tables = sorted({c["t"] for c in cols})
count = {t: BIG.get(t, SMALL.get(t, 200_000)) for t in tables}
fk = {(f["t"], f["c"]): f["p"] for f in fks}
BY_NAME = {"user_id": "users", "company_id": "companies", "session_id": "exam_sessions", "participant_id": "exam_participants",
           "attempt_id": "attempts", "task_id": "tasks", "question_id": "task_questions", "event_id": "proctor_events", "actor_id": "users"}
pk = {r["t"]: r["c"] for r in rows("""select i.indrelid::regclass::text t, a.attname c from pg_index i join pg_attribute a on a.attrelid=i.indrelid and a.attnum=i.indkey[0]
  where i.indisprimary and i.indnatts=1 and i.indrelid::regclass::text in (select tablename from pg_tables where schemaname='public')""")}
RARE = {"WAITING", "RUNNING", "SOLVING", "FOLLOWUP", "PENDING", "QUEUED", "CONFIRMING", "REFUNDING", "WITHDRAWN", "ADMIN", "MANAGER", "PROCTOR", "CHAT_HOLD"}

codes = rows("select code from proctor_event_types")
# 규칙만으로는 비현실적이거나 제약에 걸리는 컬럼
OVERRIDE = {("proctor_events", "type"): "(array[" + ",".join(f"'{r['code']}'" for r in codes) + f"])[1 + g % {len(codes)}]",
            ("proctor_events", "confidence"): "(g % 1000) / 1000.0",
            ("proctor_events", "review"): "case when g % 20 = 0 then 'OK' end"}

def expr(c):
    t, n, d = c["t"], c["c"], c["d"]
    if (t, n) in OVERRIDE:
        return OVERRIDE[(t, n)]
    if n == pk.get(t):
        return "g" if d in ("bigint", "integer") else "md5(g::text)"
    parent = fk.get((t, n)) or BY_NAME.get(n)
    if parent and count.get(parent):
        e = f"1 + (hashint4(g + {len(n)}) & 2147483647) % {count[parent]}"
        return f"case when g % 3 = 0 then {e} end" if n in ("base_task_id", "parent_task_id", "forked_from_checkpoint_id") else e
    if (t, n) in enums:
        v = enums[(t, n)]
        common = [x for x in v if x not in RARE] or v
        rare = [x for x in v if x in RARE] or v
        a = lambda xs: "(array[" + ",".join(f"'{x}'" for x in xs) + "])"
        return f"case when g % 50 = 0 then {a(rare)}[1 + (g/50) % {len(rare)}] else {a(common)}[1 + g % {len(common)}] end"
    if d.startswith("timestamp") or d == "date":
        e = "now() - (random() * interval '365 days')"
        if re.match(r"(deleted|canceled|revoked|purged|records_purged|link_expired|dismissed|refunded|refund_started|confirmation_started|lease_until|outbox)", n):
            return f"case when g % 20 = 0 then {e} end"
        return f"case when g % 50 <> 0 then {e} end" if c["n"] == "YES" else e
    if d == "boolean":
        return "g % 10 = 0"
    if d in ("bigint", "integer", "smallint", "numeric", "double precision", "real"):
        return "g % 1000" if not n.endswith("_id") else "1 + g % 100000"
    if d in ("json", "jsonb"):
        return "'{}'"
    if d == "uuid":
        return "gen_random_uuid()"
    if d in ("USER-DEFINED", "bytea", "ARRAY"):
        return "null" if c["n"] == "YES" else None
    e = "'u' || g || '@ex.com'" if "email" in n else "md5(g::text) || md5((g+1)::text)" if (c["l"] or 0) >= 43 else "'v' || g"
    return f"left({e}, {c['l']})" if c["l"] else e

for t in sys.argv[1:] or tables:
    if not count[t]:
        continue
    use = [(c["c"], expr(c)) for c in cols if c["t"] == t and c["g"] != "ALWAYS"]
    use = [(n, e) for n, e in use if e is not None]
    try:
        psql(f"insert into {t} ({','.join(n for n, _ in use)}) overriding system value select {','.join(e for _, e in use)} from generate_series(1,{count[t]}) g on conflict do nothing;")
        print(t, count[t], flush=True)
    except RuntimeError as e:
        print("FAIL", t, str(e).splitlines()[0][:200], flush=True)
psql("vacuum (analyze, parallel 0);")
print(psql("select pg_size_pretty(pg_database_size('bench')), (select sum(reltuples)::bigint from pg_class where relkind='r' and relnamespace='public'::regnamespace)"))
