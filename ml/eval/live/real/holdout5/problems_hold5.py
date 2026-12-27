"""holdout5 문제. 형식은 problems_dev.py와 같다. 규칙을 고치는 쪽은 열지 않는다."""
from datetime import date, timedelta

from domains_hold5 import SPECS


def my(m, p):
    return m if m == p else {"mysql": m, "pg": p}


def month_end(d):
    return (d.replace(day=28) + timedelta(days=4)).replace(day=1)


def problems(i, s):
    F, P, fk, A, B, S, C, T, D, R, L = s.fact, s.parent, s.fk, s.amount, s.extra, s.state, s.chan, s.at, s.done, s.ref, s.link
    common, rare, odd = s.states[0][0], s.states[-1][0], s.states[-2][0]
    chan, chan2 = s.chans[0][0], s.chans[-1][0]
    rare_grp = s.grps[-1][0]
    out = []

    def add(name, kind, query, *fixes):
        out.append((f"{s.name}-{name}", kind, query, list(fixes)))

    def span(start, end, col=T):
        return f"{col}>='{start}' and {col}<'{end}'"

    def per_db(name, kind, mysql, pg, *fixes):
        add(name, kind, my(mysql, pg), *fixes)

    days = [date(2024, 2, 3) + timedelta(days=i * 37 + k * 181) for k in range(3 if s.finance else 2)]
    for k, d in enumerate(days):
        cond, new = f"date({T})='{d}'", span(d, d + timedelta(days=1))
        for name, select, rest, tail in (
                ("total", f"count(*), sum({A}), sum({B})", "", ""),
                ("list", f"id, {fk}, {A}, {B}, {T}", f" and {S}='{odd}'", " order by id"),
                ("group", f"{C}, count(*), sum({A})", f" and {S}<>'{common}'", f" group by {C} order by {C}"),
                ("top", f"{fk}, sum({A}) v", "", f" group by {fk} order by v desc, {fk} limit 10")):
            add(f"day-{name}-{k}", "time-boundary", f"select {select} from {F} where {cond}{rest}{tail}",
                f"select {select} from {F} where {new}{rest}{tail}")

    d = days[0]
    m = date(2024, 3 + i % 8, 1)
    n = month_end(m)
    body = f"select count(*), sum({A}), max({A}) from {F} where "
    fixed = body + span(m, n)
    per_db("month-text", "date-part", f"{body}date_format({T},'%Y-%m')='{m:%Y-%m}'", f"{body}to_char({T},'YYYY-MM')='{m:%Y-%m}'", fixed)
    per_db("month-parts", "date-part", f"{body}year({T})={m.year} and month({T})={m.month}",
           f"{body}extract(year from {T})={m.year} and extract(month from {T})={m.month}", fixed)
    per_db("month-number", "date-part", f"{body}year({T})*100+month({T})={m:%Y%m}",
           f"{body}extract(year from {T})*100+extract(month from {T})={m:%Y%m}", fixed)
    add("date-between", "time-boundary", f"{body}date({T}) between '{m}' and '{m + timedelta(days=6)}'", body + span(m, m + timedelta(days=7)))
    per_db("interval-after", "date-arithmetic", f"select count(*), sum({A}) from {F} where {T} + interval 1 day > '2025-12-31'",
           f"select count(*), sum({A}) from {F} where {T} + interval '1 day' > '2025-12-31'", f"select count(*), sum({A}) from {F} where {T} > '2025-12-30'")
    per_db("days-ago", "date-arithmetic", f"select {C}, count(*) from {F} where datediff('2025-12-31', {T})<=2 group by {C} order by {C}",
           f"select {C}, count(*) from {F} where date '2025-12-31'-date({T})<=2 group by {C} order by {C}",
           f"select {C}, count(*) from {F} where {T}>='2025-12-29' group by {C} order by {C}")

    for k, pid in enumerate((2, 7) if s.finance else (3,)):
        cols = f"count(*), sum({A}), sum({B})"
        per_db(f"cast-key-{k}", "cast-column", f"select {cols} from {F} where concat({fk},'')='{pid + 9}'",
               f"select {cols} from {F} where cast({fk} as text)='{pid + 9}'", f"select {cols} from {F} where {fk}={pid + 9}")
        add(f"key-plus-{k}", "arithmetic-on-key", f"select {C}, count(*) from {F} where {fk}+0={pid + 20} group by {C} order by {C}",
            f"select {C}, count(*) from {F} where {fk}={pid + 20} group by {C} order by {C}")
    add("id-minus", "arithmetic-on-key", f"select id, {A}, {S} from {F} where id-1={s.facts // 2}", f"select id, {A}, {S} from {F} where id={s.facts // 2 + 1}")

    cols = f"id, {fk}, {A}"
    add("amount-divided", "arithmetic", f"select {cols} from {F} where {A}/10000>=9990 and {C}='{chan}' order by id",
        (f"+{F}({C}, {A})", f"select {cols} from {F} where {A}>=99900000 and {C}='{chan}' order by id"))
    add("amount-doubled", "arithmetic", f"select {cols} from {F} where {A}*2>199000000 order by id",
        (f"+{F}({A})", f"select {cols} from {F} where {A}>99500000 order by id"))
    add("amount-shifted", "arithmetic", f"select count(*), sum({A}) from {F} where {A}-1000>99000000",
        (f"+{F}({A})", f"select count(*), sum({A}) from {F} where {A}>99001000"))
    add("extra-zero", "coalesce-filter", f"select {cols}, {B} from {F} where coalesce({B},0)>4990000 order by id",
        (f"+{F}({B})", f"select {cols}, {B} from {F} where {B}>4990000 order by id"))
    add("done-coalesce", "coalesce-filter", f"select count(*), sum({A}) from {F} where coalesce({D},'1970-01-01')>='2025-12-28'",
        (f"+{F}({D})", f"select count(*), sum({A}) from {F} where {D}>='2025-12-28'"))

    ref = f"R{s.facts // 3 + i:014d}"
    add("ref-substr", "function-on-indexed", f"select id, {fk}, {A} from {F} where substring({R},1,15)='{ref}' order by id",
        f"select id, {fk}, {A} from {F} where {R}='{ref}' order by id")
    add("ref-left", "function-on-indexed", f"select count(*), sum({A}) from {F} where left({R},13)='{ref[:13]}'",
        f"select count(*), sum({A}) from {F} where {R} like '{ref[:13]}%'")
    add("ref-upper", "function-on-indexed", f"select id, {S} from {F} where upper({R})='{ref}' order by id",
        f"select id, {S} from {F} where {R}='{ref}' order by id")
    add("code-concat", "concat-match", f"select id, pname from {P} where concat({s.code},'-',{s.grp}) like 'K00001234_-%' order by id",
        f"select id, pname from {P} where {s.code} like 'K00001234_' order by id")
    add("parent-state", "concat-match", f"select count(*), sum({A}) from {F} where concat({fk},'-',{S})='{4 + i}-{common}'",
        f"select count(*), sum({A}) from {F} where {fk}={4 + i} and {S}='{common}'")

    for k, off in enumerate((150000, 600000)):
        cols = f"id, {fk}, {A}, {S}, {T}"
        add(f"deep-{k}", "deep-offset", f"select {cols} from {F} order by {T} desc, id desc limit 20 offset {off}",
            f"select {', '.join('f.' + c for c in cols.split(', '))} from (select id from {F} order by {T} desc, id desc limit 20 offset {off}) k join {F} f on f.id=k.id order by f.{T} desc, f.id desc")
    add("keyset", "keyset-pagination", f"select id, {T}, {A} from {F} where {T}>'{d}' or ({T}='{d}' and id>100) order by {T}, id limit 30",
        f"select id, {T}, {A} from {F} where {T}>='{d}' and ({T}>'{d}' or id>100) order by {T}, id limit 30")

    since = "2025-11-01"
    add("join-count", "unneeded-join", f"select count(*), sum(f.{A}) from {F} f left join {P} p on p.id=f.{fk} where f.{T}>='{since}'",
        f"select count(*), sum({A}) from {F} where {T}>='{since}'")
    add("join-group", "unneeded-join", f"select f.{C}, count(*) from {F} f left join {P} p on p.id=f.{fk} where f.{T}>='2025-12-01' group by f.{C} order by f.{C}",
        f"select {C}, count(*) from {F} where {T}>='2025-12-01' group by {C} order by {C}")
    for k, pid in enumerate((1234, 4321) if s.finance else (777,)):
        code = f"K{pid:09d}"
        add(f"parent-total-{k}", "derived-aggregate-all",
            f"select p.id, t.n, t.v from {P} p join (select {fk}, count(*) n, sum({A}) v from {F} group by {fk}) t on t.{fk}=p.id where p.{s.code}='{code}'",
            f"select p.id, count(*) n, sum(f.{A}) v from {P} p join {F} f on f.{fk}=p.id where p.{s.code}='{code}' group by p.id")
    add("outer-filter", "predicate-outside", f"select * from (select {fk}, count(*) n, sum({A}) v from {F} group by {fk}) t where t.{fk}={30 + i}",
        f"select {fk}, count(*) n, sum({A}) v from {F} where {fk}={30 + i} group by {fk}")
    add("outer-chan", "predicate-outside", f"select * from (select {C}, {S}, count(*) n from {F} group by {C}, {S}) t where t.{C}='{chan2}' order by {S}",
        (f"+{F}({C}, {S})", f"select {C}, {S}, count(*) n from {F} where {C}='{chan2}' group by {C}, {S} order by {S}"))
    ids = f"{40 + i},{41 + i},{42 + i}"
    window = f"select id, {fk}, {A}, row_number() over (partition by {fk} order by {T} desc, id desc) rn from {F}"
    add("latest-window", "window-filter-outside", f"select * from ({window}) t where t.{fk} in ({ids}) and t.rn=1 order by t.{fk}",
        f"select * from ({window} where {fk} in ({ids})) t where t.rn=1 order by t.{fk}")
    running = f"select id, {fk}, {T}, sum({A}) over (partition by {fk} order by {T}, id) run from {F}"
    add("running-window", "window-filter-outside", f"select * from ({running}) t where t.{fk}={50 + i} order by {T}, id",
        f"select * from ({running} where {fk}={50 + i}) t order by {T}, id")
    add("having-key", "having-instead-of-where", f"select {fk}, count(*), sum({A}) from {F} group by {fk} having {fk} in ({ids}) order by {fk}",
        f"select {fk}, count(*), sum({A}) from {F} where {fk} in ({ids}) group by {fk} order by {fk}")
    add("having-ref", "having-instead-of-where", f"select {R}, count(*), sum({A}) from {F} group by {R} having {R} in ('R00000000000049','R00000000000099') order by {R}",
        f"select {R}, count(*), sum({A}) from {F} where {R} in ('R00000000000049','R00000000000099') group by {R} order by {R}")
    add("duplicate-day", "duplicate-rows", f"select {R}, count(*), sum({A}) from {F} where date({T})='{d}' group by {R} having count(*)>1 order by {R}",
        f"select {R}, count(*), sum({A}) from {F} where {span(d, d + timedelta(days=1))} group by {R} having count(*)>1 order by {R}")

    code = f"K{900 + i:09d}"
    base = f"select f.id, f.{A} from {F} f join {P} p on p.id=f.{fk}"
    add("or-tables", "or-across-tables", f"{base} where p.{s.code}='{code}' or f.{R}='{ref}' order by f.id",
        f"{base} where p.{s.code}='{code}' union {base} where f.{R}='{ref}' order by id")
    either = f"select id, {A} from {F} where {R}='{ref}' or {L}={s.facts // 5} order by id"
    add("or-columns", "or-across-columns", either, f"+{F}({L})",
        (f"+{F}({L})", f"select id, {A} from {F} where {R}='{ref}' union select id, {A} from {F} where {L}={s.facts // 5} order by id"))

    add("scalar-many", "scalar-subquery",
        f"select p.id, (select count(*) from {F} f where f.{fk}=p.id) n, (select sum(f.{A}) from {F} f where f.{fk}=p.id) v, "
        f"(select sum(f.{B}) from {F} f where f.{fk}=p.id and f.{S}='{common}') e from {P} p where p.id in ({ids}) order by p.id",
        f"+{F}({fk}, {S}, {A}, {B})")
    add("scalar-latest", "scalar-subquery",
        f"select p.id, (select f.{A} from {F} f where f.{fk}=p.id order by f.{T} desc, f.id desc limit 1) last_amt from {P} p where p.id<=300 order by p.id",
        f"+{F}({fk}, {T}, id, {A})")

    recent = f"select p.id, p.pname from {P} p"
    add("distinct-join", "distinct-join", f"select distinct p.id, p.pname from {P} p join {F} f on f.{fk}=p.id where p.id<=200 and f.{S}='{odd}' order by p.id",
        f"{recent} where p.id<=200 and exists (select 1 from {F} f where f.{fk}=p.id and f.{S}='{odd}') order by p.id", f"+{F}({fk}, {S})")
    add("count-exists", "count-as-exists", f"{recent} where p.id<=300 and (select count(*) from {F} f where f.{fk}=p.id)>0 order by p.id",
        f"{recent} where p.id<=300 and exists (select 1 from {F} f where f.{fk}=p.id) order by p.id")
    add("not-in-link", "not-in-null", f"select count(*), sum({A}) from {F} where {fk}={5 + i} and id not in (select {L} from {F} where {L} is not null)",
        (f"+{F}({L})", f"select count(*), sum(f.{A}) from {F} f where f.{fk}={5 + i} and not exists (select 1 from {F} r where r.{L}=f.id)"))
    add("linked-originals", "self-join", f"select o.id, o.{A}, r.id from {F} r join {F} o on o.id=r.{L} where r.{T}>='2025-12-15' order by r.id",
        f"+{F}({T}, {L})")

    add("optional-key", "optional-filter", f"select count(*), sum({A}) from {F} where ({6 + i} is null or {fk}={6 + i})",
        f"select count(*), sum({A}) from {F} where {fk}={6 + i}")
    add("optional-range", "optional-filter", f"select {C}, count(*) from {F} where ('{since}' is null or {T}>='{since}') and ({fk}={8 + i} or {8 + i} is null) group by {C} order by {C}",
        f"select {C}, count(*) from {F} where {T}>='{since}' and {fk}={8 + i} group by {C} order by {C}")

    add("rare-state", "rare-status", f"select id, {fk}, {A}, {T} from {F} where {S}='{rare}' order by {T} desc, id desc limit 50", f"+{F}({S}, {T})")
    add("state-chan", "composite", f"select count(*), sum({A}) from {F} where {S}='{odd}' and {C}='{chan2}' and {span(m, n)}", f"+{F}({S}, {C}, {T}, {A})")
    add("open-recent", "null-column", f"select id, {fk}, {A} from {F} where {D} is null and {S}='{odd}' order by id desc limit 40", f"+{F}({D}, {S})")
    add("score-top", "missing-index", f"select id, {fk}, {A} from {F} where score=7 order by {A} desc, id limit 20", f"+{F}(score, {A})")
    add("memo-exact", "missing-index", f"select id, {A} from {F} where memo is not null and score=13 and {C}='{chan}' order by id limit 100", f"+{F}(score, {C})")
    add("grp-recent", "missing-index", f"select f.id, f.{A}, p.pname from {F} f join {P} p on p.id=f.{fk} where p.{s.grp}='{rare_grp}' and f.{T}>='2025-12-25' order by f.{T}, f.id",
        f"+{P}({s.grp})", f"+{F}({T}, {fk}, {A})")
    add("closed-parents", "missing-index", f"select id, pname, closed_at from {P} where closed_at>='2025-11-20' order by closed_at desc, id limit 30", f"+{P}(closed_at)")

    add("max-per-chan", "min-max", f"select max({T}), min({T}) from {F} where {C}='{chan2}'", f"+{F}({C}, {T})")
    add("group-max", "correlated-latest",
        f"select f.id, f.{fk}, f.{A} from {F} f where f.{fk} in ({ids}) and f.{T}=(select max(g.{T}) from {F} g where g.{fk}=f.{fk}) order by f.id",
        f"select id, {fk}, {A} from (select id, {fk}, {A}, rank() over (partition by {fk} order by {T} desc) rn from {F} where {fk} in ({ids})) t where rn=1 order by id")
    many = ",".join(str(60 + i + k) for k in range(3))
    top = f"select id, {fk}, {T}, {A} from {F} where"
    add("in-latest", "in-union", f"{top} {fk} in ({many}) order by {T} desc, id desc limit 10",
        " union all ".join(f"({top} {fk}={60 + i + k} order by {T} desc, id desc limit 10)" for k in range(3)) + f" order by {T} desc, id desc limit 10")
    add("union-distinct", "union", f"select id, {A} from {F} where {C}='{chan}' and {span(d, d + timedelta(days=2))} union select id, {A} from {F} where {C}='{chan2}' and {span(d, d + timedelta(days=2))} order by id",
        f"select id, {A} from {F} where {C} in ('{chan}','{chan2}') and {span(d, d + timedelta(days=2))} order by id")
    return out


DOMAINS = {s.name: problems(i, s) for i, s in enumerate(SPECS)}
