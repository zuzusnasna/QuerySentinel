"""holdout7 문제. 형식은 problems_dev.py와 같다. 규칙을 고치는 쪽은 열지 않는다.

초안: 아직 DB로 실측 확인하지 않았다. 확인(verify.py)을 통과한 것만 cases_hold7.json에 들어간다.
"""


def my(mysql, pg):
    return {"mysql": mysql, "pg": pg}


def build(domain, rows):
    return [(f"{domain}-{name}", kind, query, list(fixes)) for name, kind, query, *fixes in rows]


def fmt(column, mask, value, op="="):
    """날짜를 문자열로 바꿔 비교하는 조건. mask는 (MySQL, PostgreSQL)."""
    return my(f"date_format({column},'{mask[0]}'){op}'{value}'", f"to_char({column},'{mask[1]}'){op}'{value}'")


def both(template, cond):
    return my(template.format(cond["mysql"]), template.format(cond["pg"]))


YM = ("%Y%m", "YYYYMM")
YMD = ("%Y%m%d", "YYYYMMDD")


def payroll():
    S, E = "payslip", "employee"
    agg = "count(*), sum(base_amt)"
    return build("payroll", [
        ("ym-cast", "cast-column", f"select {agg} from {S} where concat(pay_ym,'')='202507'", f"select {agg} from {S} where pay_ym=202507"),
        ("ym-math", "arithmetic", f"select status_cd, count(*) from {S} where pay_ym-202500=11 group by status_cd order by status_cd",
         f"select status_cd, count(*) from {S} where pay_ym=202511 group by status_cd order by status_cd"),
        ("ym-year-mod", "date-part", f"select {agg} from {S} where mod(pay_ym,100)=3", f"select {agg} from {S} where pay_ym=202503"),
        ("ym-quarter", "arithmetic", f"select sum(deduct_amt) from {S} where floor((pay_ym-202501)/3)=3",
         f"select sum(deduct_amt) from {S} where pay_ym between 202510 and 202512"),
        ("ym-substr", "function-on-indexed", f"select count(*) from {S} where substr(concat(pay_ym,''),5,2)='12' and status_cd='H'",
         f"select count(*) from {S} where pay_ym=202512 and status_cd='H'", f"+{S}(status_cd, pay_ym)"),
        ("ym-or", "or-same-column", f"select {agg} from {S} where pay_ym*1=202501 or pay_ym*1=202502",
         f"select {agg} from {S} where pay_ym in (202501,202502)"),
        ("paid-day", "time-boundary", f"select count(*), sum(base_amt) from {S} where date(paid_at)='2025-04-25'",
         f"select count(*), sum(base_amt) from {S} where paid_at>='2025-04-25' and paid_at<'2025-04-26'"),
        ("paid-ymd", "string-date", both(f"select status_cd, count(*) from {S} where {{}} group by status_cd order by status_cd", fmt("paid_at", YMD, "20250825")),
         f"select status_cd, count(*) from {S} where paid_at>='2025-08-25' and paid_at<'2025-08-26' group by status_cd order by status_cd"),
        ("paid-hour", "time-boundary", both(f"select count(*) from {S} where {{}}", fmt("paid_at", ("%Y%m%d%H", "YYYYMMDDHH24"), "2025062511")),
         f"select count(*) from {S} where paid_at>='2025-06-25 11:00:00' and paid_at<'2025-06-25 12:00:00'"),
        ("paid-shift", "timezone-shift", my(f"select count(*) from {S} where date_sub(paid_at, interval 9 hour)>='2025-12-25'",
                                            f"select count(*) from {S} where paid_at - interval '9 hour'>=timestamp '2025-12-25'"),
         f"select count(*) from {S} where paid_at>='2025-12-25 09:00:00'"),
        ("emp-str", "cast-column", f"select pay_ym, base_amt, deduct_amt from {S} where concat(employee_id,'')='54321' order by pay_ym",
         f"select pay_ym, base_amt, deduct_amt from {S} where employee_id=54321 order by pay_ym"),
        ("emp-math", "arithmetic-on-key", f"select pay_ym, base_amt from {S} where employee_id-100000=7 order by pay_ym",
         f"select pay_ym, base_amt from {S} where employee_id=100007 order by pay_ym"),
        ("net-top", "missing-index", f"select employee_id, ot_amt from {S} where pay_ym=202509 and ot_amt is not null order by ot_amt desc, employee_id limit 20",
         f"+{S}(pay_ym, ot_amt, employee_id)"),
        ("held-all", "rare-status", f"select employee_id, pay_ym, base_amt from {S} where status_cd='H' order by base_amt desc, id limit 30", f"+{S}(status_cd, base_amt)"),
        ("cancel-emp", "missing-index", f"select employee_id, count(*) n from {S} where status_cd='C' group by employee_id order by n desc, employee_id limit 10", f"+{S}(status_cd, employee_id)"),
        ("big-ot", "missing-index", f"select id, employee_id, ot_amt from {S} where ot_amt>=880000 order by id", f"+{S}(ot_amt)"),
        ("having-ym", "having-instead-of-where", f"select pay_ym, {agg} from {S} group by pay_ym having pay_ym>=202511 order by pay_ym",
         f"select pay_ym, {agg} from {S} where pay_ym>=202511 group by pay_ym order by pay_ym"),
        ("cte-month", "predicate-outside", f"with t as (select pay_ym, status_cd, count(*) n from {S} group by pay_ym, status_cd) select * from t where pay_ym=202502 order by status_cd",
         f"select pay_ym, status_cd, count(*) n from {S} where pay_ym=202502 group by pay_ym, status_cd order by status_cd"),
        ("emp-latest", "scalar-subquery", f"select e.id, (select max(s.pay_ym) from {S} s where s.employee_id+0=e.id) last_ym from {E} e where e.id<=5 order by e.id",
         f"select e.id, (select max(s.pay_ym) from {S} s where s.employee_id=e.id) last_ym from {E} e where e.id<=5 order by e.id"),
        ("emp-sum", "derived-aggregate-all", f"select e.emp_no, t.v from {E} e join (select employee_id, sum(base_amt) v from {S} group by employee_id) t on t.employee_id=e.id where e.emp_no='E00012345'",
         f"select e.emp_no, sum(s.base_amt) v from {E} e join {S} s on s.employee_id=e.id where e.emp_no='E00012345' group by e.emp_no"),
        ("dept-month", "join", f"select e.emp_no, s.base_amt from {E} e join {S} s on s.employee_id=e.id where concat(e.dept_cd,'')='D0042' and s.pay_ym=202512 order by e.emp_no",
         f"select e.emp_no, s.base_amt from {E} e join {S} s on s.employee_id=e.id where e.dept_cd='D0042' and s.pay_ym=202512 order by e.emp_no"),
        ("emp-window", "window-filter-outside", f"select * from (select employee_id, pay_ym, sum(base_amt) over (partition by employee_id order by pay_ym) run from {S}) t where t.employee_id=999 order by pay_ym",
         f"select employee_id, pay_ym, sum(base_amt) over (partition by employee_id order by pay_ym) run from {S} where employee_id=999 order by pay_ym"),
        ("count-join", "unneeded-join", f"select count(*), sum(s.base_amt) from {S} s left join {E} e on e.id=s.employee_id where s.pay_ym=202508",
         f"select {agg} from {S} where pay_ym=202508"),
        ("deep-pay", "deep-offset", f"select id, employee_id, pay_ym, base_amt from {S} order by paid_at, id limit 20 offset 800000",
         f"select s.id, s.employee_id, s.pay_ym, s.base_amt from (select id from {S} order by paid_at, id limit 20 offset 800000) k join {S} s on s.id=k.id order by s.paid_at, s.id"),
        ("opt-emp", "optional-filter", f"select count(*), sum(base_amt) from {S} where (321 is null or employee_id=321) and (''='' or status_cd='')",
         f"select count(*), sum(base_amt) from {S} where employee_id=321"),
        ("greatest-ym", "function-on-indexed", f"select {agg} from {S} where greatest(pay_ym,202512)=pay_ym", f"select {agg} from {S} where pay_ym>=202512"),
        ("acct-strip", "function-on-indexed", f"select id, emp_no from {E} where replace(bank_acct,'-','')='00000310000' order by id",
         f"select id, emp_no from {E} where bank_acct='000-00310000' order by id"),
        ("acct-like", "concat-match", f"select id, emp_no from {E} where concat(bank_acct,'/') like '017-%/' order by id limit 50",
         f"select id, emp_no from {E} where bank_acct like '017-%' order by id limit 50"),
        ("flag-hired", "bit-flag", f"select id, emp_no from {E} where flags&8=8 and grade=5 and hired_ymd>=20240101 order by id", f"+{E}(grade, hired_ymd, flags)"),
        ("hired-year", "date-part", f"select grade, count(*) from {E} where floor(hired_ymd/10000)=2023 group by grade order by grade",
         (f"+{E}(hired_ymd, grade)", f"select grade, count(*) from {E} where hired_ymd between 20230101 and 20231231 group by grade order by grade")),
        ("emp-no-num", "function-on-indexed", my(f"select id, dept_cd from {E} where cast(substr(emp_no,2) as unsigned)=150000", f"select id, dept_cd from {E} where cast(substr(emp_no,2) as int)=150000"),
         f"select id, dept_cd from {E} where emp_no='E00150000'"),
        ("dept-exists", "count-as-exists", f"select e.id from {E} e where e.dept_cd='D0007' and (select count(*) from {S} s where s.employee_id=e.id and s.status_cd<>'P')>0 order by e.id",
         f"select e.id from {E} e where e.dept_cd='D0007' and exists (select 1 from {S} s where s.employee_id=e.id and s.status_cd<>'P') order by e.id"),
        ("never-held", "not-in", f"select count(*) from {E} where id<=3000 and id not in (select employee_id from {S} where status_cd='H')",
         f"select count(*) from {E} e where e.id<=3000 and not exists (select 1 from {S} s where s.employee_id=e.id and s.status_cd='H')"),
    ])


def custody():
    T, A, P = "sec_trade", "sec_account", "position_snap"
    agg = "count(*), sum(qty)"
    return build("custody", [
        ("day-trunc", "time-boundary", my(f"select side, {agg} from {T} where cast(ordered_at as date)='2025-10-02' group by side order by side", f"select side, {agg} from {T} where ordered_at::date='2025-10-02' group by side order by side"),
         f"select side, {agg} from {T} where ordered_at>='2025-10-02' and ordered_at<'2025-10-03' group by side order by side"),
        ("month-text", "string-date", both(f"select {agg} from {T} where {{}}", fmt("ordered_at", ("%Y-%m", "YYYY-MM"), "2025-09")),
         f"select {agg} from {T} where ordered_at>='2025-09-01' and ordered_at<'2025-10-01'"),
        ("ymd-range-text", "string-date", both(f"select {agg} from {T} where {{}}", fmt("ordered_at", YMD, "20251226", ">=")),
         f"select {agg} from {T} where ordered_at>='2025-12-26'"),
        ("t1-settle", "date-arithmetic", my(f"select count(*) from {T} where date_add(date(ordered_at), interval 2 day)='2025-11-20'", f"select count(*) from {T} where date(ordered_at)+2=date '2025-11-20'"),
         f"select count(*) from {T} where ordered_at>='2025-11-18' and ordered_at<'2025-11-19'"),
        ("isin-suffix", "function-on-indexed", f"select max(price), min(price) from {T} where substr(isin,4)='000000150'", f"select max(price), min(price) from {T} where isin='KR7000000150'"),
        ("isin-lower", "function-on-indexed", my(f"select count(*) from {T} where lower(isin)='kr7000000900' and ordered_at>='2025-01-01'", f"select count(*) from {T} where lower(isin)='kr7000000900' and ordered_at>='2025-01-01'"),
         f"select count(*) from {T} where isin='KR7000000900' and ordered_at>='2025-01-01'"),
        ("isin-day", "composite", f"select id, account_id, qty from {T} where isin='KR7000000001' and date(ordered_at)='2025-12-01' order by id",
         f"select id, account_id, qty from {T} where isin='KR7000000001' and ordered_at>='2025-12-01' and ordered_at<'2025-12-02' order by id"),
        ("acct-math", "arithmetic-on-key", f"select id, isin, qty from {T} where account_id+0=5 order by ordered_at desc, id desc limit 20",
         f"select id, isin, qty from {T} where account_id=5 order by ordered_at desc, id desc limit 20"),
        ("acct-code", "join", f"select t.id, t.isin, t.qty from {A} a join {T} t on t.account_id=a.id where right(a.acct_no,10)='0000001234' order by t.id",
         f"select t.id, t.isin, t.qty from {A} a join {T} t on t.account_id=a.id where a.acct_no='270000001234' order by t.id"),
        ("held-list", "rare-status", f"select id, account_id, isin, qty from {T} where state='HELD' order by ordered_at desc, id desc limit 30", f"+{T}(state, ordered_at)"),
        ("failed-recent", "rare-status", f"select id, account_id from {T} where state='FAILED' and ordered_at>='2025-11-01' order by id", f"+{T}(state, ordered_at)"),
        ("pending-coalesce", "coalesce-filter", f"select isin, sum(qty) from {T} where coalesce(state,'')='PENDING' and ordered_at>='2025-12-01' group by isin order by isin",
         f"+{T}(state, ordered_at, isin, qty)", (f"+{T}(state, ordered_at, isin, qty)", f"select isin, sum(qty) from {T} where state='PENDING' and ordered_at>='2025-12-01' group by isin order by isin")),
        ("block-trade", "missing-index", f"select id, account_id, isin, qty from {T} where qty>=9900 and side=2 order by id", f"+{T}(side, qty)"),
        ("amount-expr", "arithmetic", f"select count(*) from {T} where price*100>29000000", (f"+{T}(price)", f"select count(*) from {T} where price>290000")),
        ("top-isin", "top-n", f"select isin, sum(qty) v from {T} where date(ordered_at)>='2025-12-15' group by isin order by v desc, isin limit 10",
         f"select isin, sum(qty) v from {T} where ordered_at>='2025-12-15' group by isin order by v desc, isin limit 10"),
        ("buyers-distinct", "count-distinct", my(f"select count(distinct account_id) from {T} where year(ordered_at)=2025 and month(ordered_at)=7", f"select count(distinct account_id) from {T} where extract(year from ordered_at)=2025 and extract(month from ordered_at)=7"),
         f"select count(distinct account_id) from {T} where ordered_at>='2025-07-01' and ordered_at<'2025-08-01'"),
        ("union-month", "union", f"select id, qty from {T} where isin='KR7000002000' and date(ordered_at)>='2025-06-01' union select id, qty from {T} where isin='KR7000002001' and date(ordered_at)>='2025-06-01' order by id",
         f"select id, qty from {T} where isin in ('KR7000002000','KR7000002001') and ordered_at>='2025-06-01' order by id"),
        ("or-acct-isin", "or-across-columns", f"select id from {T} where concat(account_id,'')='80000' or (isin='KR7000002500' and ordered_at>='2025-12-01') order by id",
         f"select id from {T} where account_id=80000 union select id from {T} where isin='KR7000002500' and ordered_at>='2025-12-01' order by id"),
        ("keyset-tuple", "keyset-pagination", f"select id, qty from {T} where ordered_at<'2025-05-01' or (ordered_at='2025-05-01' and id<5) order by ordered_at desc, id desc limit 30",
         f"select id, qty from {T} where ordered_at<='2025-05-01' and (ordered_at<'2025-05-01' or id<5) order by ordered_at desc, id desc limit 30"),
        ("deep-trade", "deep-offset", f"select id, account_id, isin, qty, price from {T} order by ordered_at desc, id desc limit 15 offset 600000",
         f"select t.id, t.account_id, t.isin, t.qty, t.price from (select id from {T} order by ordered_at desc, id desc limit 15 offset 600000) k join {T} t on t.id=k.id order by t.ordered_at desc, t.id desc"),
        ("having-isin", "having-instead-of-where", f"select isin, {agg} from {T} group by isin having isin in ('KR7000000500','KR7000000501') order by isin",
         f"select isin, {agg} from {T} where isin in ('KR7000000500','KR7000000501') group by isin order by isin"),
        ("isin-rank", "window-filter-outside", f"select * from (select id, isin, price, row_number() over (partition by isin order by ordered_at desc, id desc) rn from {T}) t where t.isin='KR7000000777' and t.rn<=3 order by rn",
         f"select * from (select id, isin, price, row_number() over (partition by isin order by ordered_at desc, id desc) rn from {T} where isin='KR7000000777') t where t.rn<=3 order by rn"),
        ("acct-outer", "predicate-outside", f"select * from (select account_id, side, sum(qty) q from {T} group by account_id, side) t where t.account_id=300 order by side",
         f"select account_id, side, sum(qty) q from {T} where account_id=300 group by account_id, side order by side"),
        ("join-unused", "unneeded-join", f"select count(*), sum(t.qty) from {T} t left join {A} a on a.id=t.account_id where t.ordered_at>='2025-11-15'",
         f"select {agg} from {T} where ordered_at>='2025-11-15'"),
        ("tier-recent", "missing-index", f"select t.id, t.qty from {A} a join {T} t on t.account_id=a.id where a.tier='S' and t.ordered_at>='2025-12-20' order by t.id",
         f"+{A}(tier)", f"+{T}(ordered_at, account_id, qty)"),
        ("acct-volume", "derived-aggregate-all", f"select a.acct_no, t.n from {A} a join (select account_id, count(*) n from {T} group by account_id) t on t.account_id=a.id where a.acct_no='270000000010'",
         f"select a.acct_no, count(*) n from {A} a join {T} t on t.account_id=a.id where a.acct_no='270000000010' group by a.acct_no"),
        ("acct-last", "correlated-latest", f"select a.id, (select t.isin from {T} t where concat(t.account_id,'')=concat(a.id,'') order by t.ordered_at desc, t.id desc limit 1) isin from {A} a where a.id<=3 order by a.id",
         f"select a.id, (select t.isin from {T} t where t.account_id=a.id order by t.ordered_at desc, t.id desc limit 1) isin from {A} a where a.id<=3 order by a.id"),
        ("snap-month", "string-date", both(f"select count(*), sum(eval_amt) from {P} where {{}}", fmt("snap_on", YM, "202506")),
         f"select count(*), sum(eval_amt) from {P} where snap_on>='2025-06-01' and snap_on<'2025-07-01'"),
        ("snap-lastday", "date-arithmetic", my(f"select count(*), sum(qty) from {P} where datediff('2025-12-31',snap_on)=0", f"select count(*), sum(qty) from {P} where date '2025-12-31'-snap_on=0"),
         f"select count(*), sum(qty) from {P} where snap_on='2025-12-31'"),
        ("snap-acct", "cast-column", f"select snap_on, isin, qty from {P} where concat(account_id,'')='4242' order by snap_on, id",
         f"select snap_on, isin, qty from {P} where account_id=4242 order by snap_on, id"),
        ("snap-isin", "missing-index", f"select account_id, qty from {P} where isin='KR7000001234' and snap_on='2025-09-30' order by account_id", f"+{P}(isin, snap_on)"),
        ("snap-max", "min-max", f"select max(eval_amt) from {P} where concat(snap_on,'')='2025-03-31'", f"+{P}(snap_on, eval_amt)",
         f"select max(eval_amt) from {P} where snap_on='2025-03-31'"),
        ("snap-latest", "correlated-latest", f"select p.isin, p.qty from {P} p where p.account_id=77 and p.snap_on=(select max(x.snap_on) from {P} x where x.account_id+0=p.account_id) order by p.isin, p.id",
         f"select p.isin, p.qty from {P} p where p.account_id=77 and p.snap_on=(select max(x.snap_on) from {P} x where x.account_id=p.account_id) order by p.isin, p.id"),
        ("snap-zero", "negation", f"select count(*) from {P} where not (qty>0) and snap_on='2025-08-31'", f"+{P}(snap_on, qty)"),
        ("owner-upper", "function-on-indexed", my(f"select id, acct_no from {A} where upper(owner_name)='ECO HOLDER 1234'", f"select id, acct_no from {A} where lower(owner_name)='eco holder 1234'"),
         f"select id, acct_no from {A} where owner_name='eco holder 1234'"),
    ])


def invoice():
    T, C = "tax_invoice", "company"
    agg = "count(*), sum(supply_amt), sum(tax_amt)"
    return build("invoice", [
        ("ym-left", "function-on-unindexed", f"select {agg} from {T} where concat(write_ym,'')='202510' and status=3", f"+{T}(write_ym, status)"),
        ("issued-ym", "string-date", both(f"select {agg} from {T} where {{}}", fmt("issued_at", YM, "202505")),
         f"select {agg} from {T} where issued_at>='2025-05-01' and issued_at<'2025-06-01'"),
        ("issued-q", "date-part", f"select status, count(*) from {T} where extract(year from issued_at)=2025 and extract(quarter from issued_at)=2 group by status order by status",
         f"select status, count(*) from {T} where issued_at>='2025-04-01' and issued_at<'2025-07-01' group by status order by status"),
        ("no-prefix", "function-on-indexed", f"select {agg} from {T} where substr(issue_no,1,8)='20251103'", f"select {agg} from {T} where issue_no like '20251103-%'"),
        ("no-strip", "function-on-indexed", f"select id, supplier_id from {T} where replace(issue_no,'-','') like '20240315%' order by id limit 40",
         f"select id, supplier_id from {T} where issue_no like '20240315-%' order by id limit 40"),
        ("supplier-str", "cast-column", f"select id, issued_at, supply_amt from {T} where concat(supplier_id,'')='2' order by issued_at desc, id desc limit 20",
         f"select id, issued_at, supply_amt from {T} where supplier_id=2 order by issued_at desc, id desc limit 20"),
        ("supplier-month", "composite", f"select {agg} from {T} where supplier_id=1 and write_ym='202512'", f"+{T}(supplier_id, write_ym)"),
        ("buyer-math", "arithmetic-on-key", f"select id, supply_amt from {T} where buyer_id*2=60000 order by id", f"select id, supply_amt from {T} where buyer_id=30000 order by id"),
        ("corp-no-lpad", "function-on-indexed", f"select id, corp_name from {C} where cast(corp_no as decimal(12,0))=7919000 order by id",
         f"select id, corp_name from {C} where corp_no='0007919000' order by id"),
        ("corp-join", "join", f"select t.id, t.supply_amt from {C} c join {T} t on t.buyer_id=c.id where trim(c.corp_no)='0000007919' order by t.id",
         f"select t.id, t.supply_amt from {C} c join {T} t on t.buyer_id=c.id where c.corp_no='0000007919' order by t.id"),
        ("corp-name-cat", "concat-match", f"select id, sector from {C} where concat(corp_name,'(',sector,')')='mini corp 500(MF)'", f"select id, sector from {C} where corp_name='mini corp 500' and sector='MF'"),
        ("void-list", "rare-status", f"select id, supplier_id, supply_amt from {T} where status=9 order by issued_at desc, id desc limit 30", f"+{T}(status, issued_at)"),
        ("amend-month", "rare-status", f"select id, amended_of, supply_amt from {T} where status=2 and issued_at>='2025-12-01' order by id", f"+{T}(status, issued_at)"),
        ("amend-of", "missing-index", f"select id, issue_no from {T} where amended_of between 1000 and 1100 order by id", f"+{T}(amended_of)"),
        ("amend-self", "self-join", f"select o.id, a.id from {T} o join {T} a on a.amended_of=o.id where o.supplier_id=4000 order by o.id, a.id", f"+{T}(amended_of)"),
        ("big-supply", "missing-index", f"select id, supplier_id, supply_amt from {T} order by supply_amt desc, id limit 20", f"+{T}(supply_amt)"),
        ("tax-mismatch", "column-arithmetic", f"select id from {T} where tax_amt>supply_amt*0.5 and issued_at>='2025-12-25' order by id limit 50",
         f"+{T}(issued_at, tax_amt, supply_amt)"),
        ("total-expr", "arithmetic", f"select count(*) from {T} where supply_amt+tax_amt>10500000",
         (f"+{T}(supply_amt, tax_amt)", f"select count(*) from {T} where supply_amt>9400000 and supply_amt+tax_amt>10500000")),
        ("nullif-status", "coalesce-filter", f"select count(*) from {T} where nullif(status,1)=3 and date(issued_at)>='2025-07-01'",
         (f"+{T}(status, issued_at)", f"select count(*) from {T} where status=3 and issued_at>='2025-07-01'")),
        ("status-not", "negation", f"select id, status from {T} where status not in (1,2) and issued_at>='2025-09-01' order by id",
         (f"+{T}(status, issued_at)", f"select id, status from {T} where status in (3,9) and issued_at>='2025-09-01' order by id")),
        ("day-union-all", "union", f"select 'a' d, count(*) from {T} where date(issued_at)='2025-12-10' union all select 'b', count(*) from {T} where date(issued_at)='2025-12-11' order by d",
         f"select 'a' d, count(*) from {T} where issued_at>='2025-12-10' and issued_at<'2025-12-11' union all select 'b', count(*) from {T} where issued_at>='2025-12-11' and issued_at<'2025-12-12' order by d"),
        ("day-pivot", "pivot-case", f"select sum(case when date(issued_at)='2025-12-29' then supply_amt end), sum(case when date(issued_at)='2025-12-30' then supply_amt end) from {T}",
         f"select sum(case when date(issued_at)='2025-12-29' then supply_amt end), sum(case when date(issued_at)='2025-12-30' then supply_amt end) from {T} where issued_at>='2025-12-29'"),
        ("case-where", "case-filter", f"select count(*) from {T} where case when issued_at>='2025-12-20' then 1 else 0 end=1", f"select count(*) from {T} where issued_at>='2025-12-20'"),
        ("least-cut", "function-on-indexed", f"select count(*), max(supply_amt) from {T} where greatest(issued_at, timestamp '2025-12-22 00:00:00')=issued_at",
         f"select count(*), max(supply_amt) from {T} where issued_at>='2025-12-22'"),
        ("top-suppliers", "top-n", f"select supplier_id, sum(supply_amt) v from {T} where write_ym='202511' group by supplier_id order by v desc, supplier_id limit 10",
         f"+{T}(write_ym, supplier_id, supply_amt)"),
        ("sector-join", "missing-index", f"select t.id, t.supply_amt from {C} c join {T} t on t.supplier_id=c.id where c.sector='GV' and t.issued_at>='2025-12-28' order by t.id",
         f"+{C}(sector)", f"+{T}(issued_at, supplier_id, supply_amt)"),
        ("supplier-sum", "derived-aggregate-all", f"select c.corp_name, t.v from {C} c join (select supplier_id, sum(supply_amt) v from {T} group by supplier_id) t on t.supplier_id=c.id where c.corp_name='eco corp 900'",
         f"select c.corp_name, sum(t.supply_amt) v from {C} c join {T} t on t.supplier_id=c.id where c.corp_name='eco corp 900' group by c.corp_name"),
        ("corp-last", "scalar-subquery", f"select c.id, (select max(t.issued_at) from {T} t where t.supplier_id+0=c.id) last_at from {C} c where c.id<=4 order by c.id",
         f"select c.id, (select max(t.issued_at) from {T} t where t.supplier_id=c.id) last_at from {C} c where c.id<=4 order by c.id"),
        ("never-supplied", "anti-join", my(f"select c.id from {C} c left join {T} t on t.supplier_id=c.id and year(t.issued_at)=2025 where c.id>99000 and t.id is null order by c.id",
            f"select c.id from {C} c left join {T} t on t.supplier_id=c.id and extract(year from t.issued_at)=2025 where c.id>99000 and t.id is null order by c.id"),
         f"select c.id from {C} c where c.id>99000 and not exists (select 1 from {T} t where t.supplier_id=c.id and t.issued_at>='2025-01-01' and t.issued_at<'2026-01-01') order by c.id"),
        ("page-count", "count-join", f"select count(*) from {T} t left join {C} c on c.id=t.supplier_id where date(t.issued_at)>='2025-10-01'",
         f"select count(*) from {T} where issued_at>='2025-10-01'"),
        ("deep-inv", "deep-offset", f"select id, issue_no, supply_amt, status from {T} order by issue_no desc limit 20 offset 500000",
         f"select t.id, t.issue_no, t.supply_amt, t.status from (select id from {T} order by issue_no desc limit 20 offset 500000) k join {T} t on t.id=k.id order by t.issue_no desc"),
        ("having-buyer", "having-instead-of-where", f"select buyer_id, {agg} from {T} group by buyer_id having buyer_id between 700 and 702 order by buyer_id",
         f"select buyer_id, {agg} from {T} where buyer_id between 700 and 702 group by buyer_id order by buyer_id"),
        ("in-list-str", "cast-column", f"select id, supplier_id from {T} where concat(buyer_id,'') in ('11','12') order by id", f"select id, supplier_id from {T} where buyer_id in (11,12) order by id"),
    ])


def p2p():
    L, I, R = "loan", "invest", "repay"
    agg = "count(*), sum(amt)"
    return build("p2p", [
        ("due-math", "arithmetic", f"select count(*), sum(principal) from {R} where due_ymd-20250000=701", f"select count(*), sum(principal) from {R} where due_ymd=20250701"),
        ("due-month-div", "date-part", f"select count(*), sum(principal) from {R} where floor(due_ymd/100)=202509",
         f"select count(*), sum(principal) from {R} where due_ymd between 20250901 and 20250930"),
        ("due-str", "function-on-indexed", f"select count(*), sum(interest) from {R} where substr(concat(due_ymd,''),1,6)='202411'",
         f"select count(*), sum(interest) from {R} where due_ymd>=20241101 and due_ymd<20241201"),
        ("due-date-conv", "cast-column", my(f"select count(*) from {R} where str_to_date(concat(due_ymd,''),'%Y%m%d')>='2025-12-15'", f"select count(*) from {R} where to_date(cast(due_ymd as text),'YYYYMMDD')>=date '2025-12-15'"),
         f"select count(*) from {R} where due_ymd>=20251215"),
        ("overdue", "null-column", f"select loan_id, round_no, principal from {R} where paid_ymd is null and due_ymd*1<20240201 order by loan_id, round_no limit 50",
         f"select loan_id, round_no, principal from {R} where paid_ymd is null and due_ymd<20240201 order by loan_id, round_no limit 50", f"+{R}(paid_ymd, due_ymd)"),
        ("overdue-coalesce", "coalesce-filter", f"select count(*), sum(principal) from {R} where coalesce(paid_ymd,0)=0 and due_ymd between 20250101 and 20250131",
         f"select count(*), sum(principal) from {R} where paid_ymd is null and due_ymd between 20250101 and 20250131"),
        ("paid-late", "column-compare", f"select loan_id, round_no from {R} where paid_ymd>due_ymd+80 and concat(due_ymd,'') like '202510%' order by loan_id",
         f"select loan_id, round_no from {R} where paid_ymd>due_ymd+80 and due_ymd between 20251001 and 20251031 order by loan_id"),
        ("paid-on", "missing-index", f"select count(*), sum(principal) from {R} where paid_ymd=20250615", f"+{R}(paid_ymd, principal)"),
        ("loan-str", "cast-column", f"select round_no, due_ymd, paid_ymd from {R} where concat(loan_id,'')='12345' order by round_no",
         f"select round_no, due_ymd, paid_ymd from {R} where loan_id=12345 order by round_no"),
        ("loan-math", "arithmetic-on-key", f"select sum(principal), sum(interest) from {R} where loan_id-1=500", f"select sum(principal), sum(interest) from {R} where loan_id=501"),
        ("principal-top", "missing-index", f"select loan_id, principal from {R} order by principal desc, id limit 25", f"+{R}(principal)"),
        ("repay-window", "window-filter-outside", f"select * from (select loan_id, round_no, sum(principal) over (partition by loan_id order by round_no) run from {R}) t where t.loan_id=888 order by round_no",
         f"select loan_id, round_no, sum(principal) over (partition by loan_id order by round_no) run from {R} where loan_id=888 order by round_no"),
        ("repay-having", "having-instead-of-where", f"select due_ymd, count(*) from {R} group by due_ymd having due_ymd between 20250301 and 20250305 order by due_ymd",
         f"select due_ymd, count(*) from {R} where due_ymd between 20250301 and 20250305 group by due_ymd order by due_ymd"),
        ("late-loans", "distinct-join", f"select distinct l.id, l.loan_no from {L} l join {R} r on r.loan_id=l.id where l.state='DEFAULT' and r.paid_ymd is null order by l.id",
         f"+{L}(state)", f"select l.id, l.loan_no from {L} l where l.state='DEFAULT' and exists (select 1 from {R} r where r.loan_id=l.id and r.paid_ymd is null) order by l.id"),
        ("unpaid-join", "derived-aggregate-all", f"select l.loan_no, t.v from {L} l join (select loan_id, sum(principal) v from {R} where paid_ymd is null group by loan_id) t on t.loan_id=l.id where l.borrower_id=100 order by l.loan_no",
         f"select l.loan_no, sum(r.principal) v from {L} l join {R} r on r.loan_id=l.id where r.paid_ymd is null and l.borrower_id=100 group by l.loan_no order by l.loan_no"),
        ("loan-no-num", "function-on-indexed", my(f"select id, rate from {L} where cast(substr(loan_no,4) as unsigned)=54321", f"select id, rate from {L} where cast(substr(loan_no,4) as int)=54321"),
         f"select id, rate from {L} where loan_no='PL-000054321'"),
        ("invest-day", "time-boundary", f"select {agg} from {I} where date(invested_at)='2025-05-20' and canceled='N'",
         f"select {agg} from {I} where invested_at>='2025-05-20' and invested_at<'2025-05-21' and canceled='N'"),
        ("invest-ym", "string-date", both(f"select {agg} from {I} where {{}}", fmt("invested_at", YM, "202412")),
         f"select {agg} from {I} where invested_at>='2024-12-01' and invested_at<'2025-01-01'"),
        ("invest-recent-diff", "date-arithmetic", my(f"select {agg} from {I} where timestampdiff(day, invested_at, '2025-12-31')<5", f"select {agg} from {I} where timestamp '2025-12-31'-invested_at<interval '5 day'"),
         f"select {agg} from {I} where invested_at>'2025-12-26'"),
        ("investor-math", "arithmetic-on-key", f"select loan_id, amt, invested_at from {I} where investor_id+0=3 order by invested_at desc, id desc limit 30",
         f"select loan_id, amt, invested_at from {I} where investor_id=3 order by invested_at desc, id desc limit 30"),
        ("investor-year", "composite", my(f"select {agg} from {I} where investor_id=1 and year(invested_at)=2025", f"select {agg} from {I} where investor_id=1 and extract(year from invested_at)=2025"),
         f"select {agg} from {I} where investor_id=1 and invested_at>='2025-01-01' and invested_at<'2026-01-01'"),
        ("cancel-recent", "missing-index", f"select id, loan_id, amt from {I} where canceled='Y' order by invested_at desc, id desc limit 30", f"+{I}(canceled, invested_at)"),
        ("whale", "missing-index", f"select investor_id, loan_id, amt from {I} where amt>=9800000 order by amt desc, id limit 50", f"+{I}(amt)"),
        ("amt-expr", "arithmetic", f"select count(*) from {I} where amt/10000>=990", (f"+{I}(amt)", f"select count(*) from {I} where amt>=9900000")),
        ("loan-invest-sum", "scalar-subquery", f"select l.id, (select sum(i.amt) from {I} i where concat(i.loan_id,'')=concat(l.id,'')) v from {L} l where l.id<=3 order by l.id",
         f"select l.id, (select sum(i.amt) from {I} i where i.loan_id=l.id) v from {L} l where l.id<=3 order by l.id"),
        ("invest-outer", "predicate-outside", f"select * from (select loan_id, canceled, {agg} from {I} group by loan_id, canceled) t where t.loan_id=4321 order by canceled",
         f"select loan_id, canceled, {agg} from {I} where loan_id=4321 group by loan_id, canceled order by canceled"),
        ("top-investor", "top-n", f"select investor_id, sum(amt) v from {I} where date(invested_at)>='2025-12-01' group by investor_id order by v desc, investor_id limit 10",
         f"select investor_id, sum(amt) v from {I} where invested_at>='2025-12-01' group by investor_id order by v desc, investor_id limit 10"),
        ("invest-distinct", "count-distinct", both(f"select count(distinct investor_id) from {I} where {{}}", fmt("invested_at", YM, "202502")),
         f"select count(distinct investor_id) from {I} where invested_at>='2025-02-01' and invested_at<'2025-03-01'"),
        ("deep-invest", "deep-offset", f"select id, loan_id, investor_id, amt from {I} order by invested_at, id limit 20 offset 700000",
         f"select i.id, i.loan_id, i.investor_id, i.amt from (select id from {I} order by invested_at, id limit 20 offset 700000) k join {I} i on i.id=k.id order by i.invested_at, i.id"),
        ("join-unused", "unneeded-join", f"select {agg} from {I} i left join {L} l on l.id=i.loan_id where i.invested_at>='2025-11-20'", f"select {agg} from {I} where invested_at>='2025-11-20'"),
        ("product-invest", "missing-index", f"select i.id, i.amt from {L} l join {I} i on i.loan_id=l.id where l.product='ART' and i.invested_at>='2025-12-25' order by i.id",
         f"+{L}(product)", f"+{I}(invested_at, loan_id, amt)"),
        ("borrower-or", "or-across-columns", f"select id, loan_no from {L} where concat(borrower_id,'')='777' or loan_no='PL-000000009' order by id",
         f"select id, loan_no from {L} where borrower_id=777 or loan_no='PL-000000009' order by id"),
        ("opt-loan", "optional-filter", f"select {agg} from {I} where (99 is null or loan_id=99) and ('A'='A' or canceled='A')", f"select {agg} from {I} where loan_id=99"),
    ])


def lab():
    O, R, P = "lab_order", "lab_result", "patient"
    return build("lab", [
        ("order-day", "time-boundary", f"select dept, count(*) from {O} where date(ordered_at)='2025-03-03' group by dept order by dept",
         f"select dept, count(*) from {O} where ordered_at>='2025-03-03' and ordered_at<'2025-03-04' group by dept order by dept"),
        ("order-ym", "string-date", both(f"select count(*), sum(urgent) from {O} where {{}}", fmt("ordered_at", YM, "202508")),
         f"select count(*), sum(urgent) from {O} where ordered_at>='2025-08-01' and ordered_at<'2025-09-01'"),
        ("order-since", "date-arithmetic", my(f"select count(*) from {O} where to_days(ordered_at)>=to_days('2025-12-20')", f"select count(*) from {O} where date(ordered_at)-date '2025-12-20'>=0"),
         f"select count(*) from {O} where ordered_at>='2025-12-20'"),
        ("order-plus", "date-arithmetic", my(f"select count(*) from {O} where ordered_at + interval 3 day > '2025-12-30'", f"select count(*) from {O} where ordered_at + interval '3 day' > timestamp '2025-12-30'"),
         f"select count(*) from {O} where ordered_at>'2025-12-27'"),
        ("er-night", "missing-index", f"select id, patient_id, ordered_at from {O} where dept='NM' and urgent=1 order by ordered_at desc, id desc limit 30", f"+{O}(dept, urgent, ordered_at)"),
        ("patient-str", "cast-column", f"select id, ordered_at from {O} where concat(patient_id,'')='10' order by ordered_at desc, id desc limit 20",
         f"select id, ordered_at from {O} where patient_id=10 order by ordered_at desc, id desc limit 20"),
        ("barcode-lower", "function-on-indexed", my(f"select id, patient_id from {O} where lower(barcode)='lb0000900000'", f"select id, patient_id from {O} where lower(barcode)='lb0000900000'"),
         f"select id, patient_id from {O} where barcode='LB0000900000'"),
        ("barcode-num", "function-on-indexed", my(f"select id, patient_id from {O} where cast(substr(barcode,3) as unsigned)=123456", f"select id, patient_id from {O} where cast(substr(barcode,3) as bigint)=123456"),
         f"select id, patient_id from {O} where barcode='LB0000123456'"),
        ("chart-join", "join", f"select o.id, o.ordered_at from {P} p join {O} o on o.patient_id=p.id where ltrim(p.chart_no)='00000025' order by o.id",
         f"select o.id, o.ordered_at from {P} p join {O} o on o.patient_id=p.id where p.chart_no='00000025' order by o.id"),
        ("urgent-results", "missing-index", f"select o.id, r.item_cd, r.val from {O} o join {R} r on r.order_id=o.id where o.dept='NM' and o.ordered_at>='2025-12-28' order by o.id, r.id",
         f"+{O}(dept, ordered_at)"),
        ("item-str", "function-on-indexed", f"select count(*), avg(val) from {R} where concat(item_cd,'')='L0002' and reported_at>='2025-10-01'",
         f"select count(*), avg(val) from {R} where item_cd='L0002' and reported_at>='2025-10-01'"),
        ("item-num", "function-on-indexed", my(f"select max(val) from {R} where cast(substr(item_cd,2) as unsigned)=250", f"select max(val) from {R} where cast(substr(item_cd,2) as int)=250"),
         f"select max(val) from {R} where item_cd='L0250'"),
        ("item-day", "composite", f"select id, order_id, val from {R} where item_cd='L0001' and date(reported_at)='2025-07-07' order by id",
         f"select id, order_id, val from {R} where item_cd='L0001' and reported_at>='2025-07-07' and reported_at<'2025-07-08' order by id"),
        ("item-in-like", "like-suffix", f"select item_cd, count(*) from {R} where right(item_cd,4) in ('0298','0299') group by item_cd order by item_cd",
         f"select item_cd, count(*) from {R} where item_cd in ('L0298','L0299') group by item_cd order by item_cd"),
        ("reported-day", "time-boundary", f"select flag, count(*) from {R} where date(reported_at)='2025-11-11' group by flag order by flag",
         f"select flag, count(*) from {R} where reported_at>='2025-11-11' and reported_at<'2025-11-12' group by flag order by flag"),
        ("reported-hour", "time-boundary", both(f"select count(*) from {R} where {{}}", fmt("reported_at", ("%Y%m%d%H", "YYYYMMDDHH24"), "2025081509")),
         f"select count(*) from {R} where reported_at>='2025-08-15 09:00:00' and reported_at<'2025-08-15 10:00:00'"),
        ("unreported", "null-column", f"select id, order_id, item_cd from {R} where reported_at is null and item_cd='L0010' order by id limit 50", f"+{R}(item_cd, reported_at, id)"),
        ("panic-flag", "rare-status", f"select id, order_id, val from {R} where flag='P' order by reported_at desc, id desc limit 40", f"+{R}(flag, reported_at)"),
        ("flag-coalesce", "coalesce-filter", f"select count(*) from {R} where coalesce(flag,'N')='P' and reported_at>='2025-09-01'",
         (f"+{R}(flag, reported_at)", f"select count(*) from {R} where flag='P' and reported_at>='2025-09-01'")),
        ("over-ref", "column-compare", f"select count(*) from {R} where val>ref_high and date(reported_at)='2025-06-06'",
         f"select count(*) from {R} where val>ref_high and reported_at>='2025-06-06' and reported_at<'2025-06-07'"),
        ("ratio", "column-arithmetic", f"select id, val, ref_high from {R} where val/ref_high>=1.1 and item_cd='L0100' order by id", f"+{R}(item_cd, val, ref_high)"),
        ("order-mod", "arithmetic-on-key", f"select item_cd, val from {R} where order_id*3=300000 order by item_cd, id", f"select item_cd, val from {R} where order_id=100000 order by item_cd, id"),
        ("order-having", "having-instead-of-where", f"select order_id, count(*), max(val) from {R} group by order_id having order_id in (5000,5001) order by order_id",
         f"select order_id, count(*), max(val) from {R} where order_id in (5000,5001) group by order_id order by order_id"),
        ("item-outer", "predicate-outside", f"select * from (select item_cd, flag, count(*) n from {R} group by item_cd, flag) t where t.item_cd='L0200' order by flag",
         f"select item_cd, flag, count(*) n from {R} where item_cd='L0200' group by item_cd, flag order by flag"),
        ("item-latest", "window-filter-outside", f"select * from (select id, item_cd, val, row_number() over (partition by item_cd order by reported_at desc, id desc) rn from {R} where reported_at is not null) t where t.item_cd='L0150' and t.rn<=5 order by rn",
         f"select * from (select id, item_cd, val, row_number() over (partition by item_cd order by reported_at desc, id desc) rn from {R} where reported_at is not null and item_cd='L0150') t where t.rn<=5 order by rn"),
        ("patient-orders", "derived-aggregate-all", f"select p.chart_no, t.n from {P} p join (select patient_id, count(*) n from {O} group by patient_id) t on t.patient_id=p.id where p.chart_no='00000003'",
         f"select p.chart_no, count(*) n from {P} p join {O} o on o.patient_id=p.id where p.chart_no='00000003' group by p.chart_no"),
        ("patient-last", "scalar-subquery", f"select p.id, (select max(o.ordered_at) from {O} o where o.patient_id+0=p.id) last_at from {P} p where p.id<=5 order by p.id",
         f"select p.id, (select max(o.ordered_at) from {O} o where o.patient_id=p.id) last_at from {P} p where p.id<=5 order by p.id"),
        ("order-result-count", "count-join", f"select count(*) from {O} o left join {P} p on p.id=o.patient_id where date(o.ordered_at)>='2025-11-01'",
         f"select count(*) from {O} where ordered_at>='2025-11-01'"),
        ("deep-results", "deep-offset", f"select id, order_id, item_cd, val from {R} order by reported_at desc, id desc limit 20 offset 400000",
         f"select r.id, r.order_id, r.item_cd, r.val from (select id from {R} order by reported_at desc, id desc limit 20 offset 400000) k join {R} r on r.id=k.id order by r.reported_at desc, r.id desc"),
        ("result-exists", "count-as-exists", f"select o.id from {O} o where o.id<=2000 and (select count(*) from {R} r where r.order_id=o.id and r.flag is not null)>0 order by o.id",
         f"select o.id from {O} o where o.id<=2000 and exists (select 1 from {R} r where r.order_id=o.id and r.flag is not null) order by o.id"),
        ("birth-md", "function-on-unindexed", f"select count(*) from {P} where substr(birth_ymd,5,4)='0229'", f"+{P}(birth_ymd)"),
        ("birth-year", "string-date", f"select sex, count(*) from {P} where left(birth_ymd,4)='1977' group by sex order by sex",
         f"select sex, count(*) from {P} where birth_ymd>='19770101' and birth_ymd<'19780101' group by sex order by sex"),
        ("name-birth", "function-on-indexed", f"select id, chart_no from {P} where concat(pname,birth_ymd) like 'max-4321%' order by id",
         f"select id, chart_no from {P} where pname='max-4321' order by id"),
        ("age-calc", "date-arithmetic", my(f"select count(*) from {P} where timestampdiff(year, str_to_date(birth_ymd,'%Y%m%d'), '2025-12-31')>=84", f"select count(*) from {P} where extract(year from age(date '2025-12-31', to_date(birth_ymd,'YYYYMMDD')))>=84"),
         f"select count(*) from {P} where birth_ymd<='19411231'"),
    ])


def harbor():
    M, V, B = "cntr_move", "vessel", "booking"
    agg = "count(*), sum(weight_kg)"
    return build("harbor", [
        ("day-moves", "time-boundary", f"select move_kind, {agg} from {M} where date(moved_at)='2025-02-14' group by move_kind order by move_kind",
         f"select move_kind, {agg} from {M} where moved_at>='2025-02-14' and moved_at<'2025-02-15' group by move_kind order by move_kind"),
        ("shift-night", "timezone-shift", my(f"select {agg} from {M} where date(moved_at - interval 6 hour)='2025-07-20'", f"select {agg} from {M} where date(moved_at - interval '6 hour')='2025-07-20'"),
         f"select {agg} from {M} where moved_at>='2025-07-20 06:00:00' and moved_at<'2025-07-21 06:00:00'"),
        ("month-moves", "string-date", both(f"select move_kind, count(*) from {M} where {{}} group by move_kind order by move_kind", fmt("moved_at", YM, "202503")),
         f"select move_kind, count(*) from {M} where moved_at>='2025-03-01' and moved_at<'2025-04-01' group by move_kind order by move_kind"),
        ("week-like", "string-date", my(f"select {agg} from {M} where moved_at like '2025-12-0%'", f"select {agg} from {M} where cast(moved_at as text) like '2025-12-0%'"),
         f"select {agg} from {M} where moved_at>='2025-12-01' and moved_at<'2025-12-10'"),
        ("cntr-lower", "function-on-indexed", my(f"select move_kind, moved_at, block from {M} where lower(cntr_no)='msku0001234' order by moved_at, id", f"select move_kind, moved_at, block from {M} where lower(cntr_no)='msku0001234' order by moved_at, id"),
         f"select move_kind, moved_at, block from {M} where cntr_no='MSKU0001234' order by moved_at, id"),
        ("cntr-split", "concat-match", f"select id, moved_at from {M} where concat(substr(cntr_no,1,4),'-',substr(cntr_no,5))='HDMU-0100000' order by id",
         f"select id, moved_at from {M} where cntr_no='HDMU0100000' order by id"),
        ("cntr-owner", "function-on-indexed", f"select count(*) from {M} where left(cntr_no,7)='ONEY000'", f"select count(*) from {M} where cntr_no like 'ONEY000%'"),
        ("cntr-last", "composite", f"select block, moved_at from {M} where trim(cntr_no)='CMAU0054321' order by moved_at desc, id desc limit 1",
         f"select block, moved_at from {M} where cntr_no='CMAU0054321' order by moved_at desc, id desc limit 1"),
        ("vessel-math", "arithmetic-on-key", f"select {agg} from {M} where vessel_id+100=130", f"select {agg} from {M} where vessel_id=30"),
        ("vessel-recent", "function-on-indexed", f"select id, cntr_no, moved_at from {M} where concat(vessel_id,'')='1' order by moved_at desc, id desc limit 20",
         f"select id, cntr_no, moved_at from {M} where vessel_id=1 order by moved_at desc, id desc limit 20"),
        ("imo-join", "join", f"select m.move_kind, count(*) from {V} v join {M} m on m.vessel_id=v.id where concat(v.imo,'')='9000077' group by m.move_kind order by m.move_kind",
         f"select m.move_kind, count(*) from {V} v join {M} m on m.vessel_id=v.id where v.imo='9000077' group by m.move_kind order by m.move_kind"),
        ("damage-list", "rare-status", f"select id, cntr_no, block, moved_at from {M} where move_kind='DAMAGE' order by moved_at desc, id desc limit 30", f"+{M}(move_kind, moved_at)"),
        ("damage-upper", "function-on-unindexed", my(f"select count(*) from {M} where lower(move_kind)='damage' and date(moved_at)>='2025-10-01'", f"select count(*) from {M} where lower(move_kind)='damage' and date(moved_at)>='2025-10-01'"),
         (f"+{M}(move_kind, moved_at)", f"select count(*) from {M} where move_kind='DAMAGE' and moved_at>='2025-10-01'")),
        ("block-day", "missing-index", f"select id, cntr_no from {M} where block='R07' and moved_at>='2025-12-20' order by id", f"+{M}(block, moved_at)"),
        ("block-prefix", "function-on-unindexed", f"select block, count(*) from {M} where substr(block,1,1)='R' and moved_at>='2025-12-15' group by block order by block",
         (f"+{M}(block, moved_at)", f"+{M}(moved_at, block)")),
        ("no-seal", "null-column", f"select id, cntr_no, moved_at from {M} where seal_no is null and move_kind='OUT' order by moved_at desc, id desc limit 40", f"+{M}(seal_no, move_kind, moved_at)"),
        ("seal-find", "missing-index", f"select id, cntr_no from {M} where seal_no='S000777' order by id", f"+{M}(seal_no)"),
        ("heavy", "missing-index", f"select id, cntr_no, weight_kg from {M} where weight_kg>=31990 order by weight_kg desc, id limit 20", f"+{M}(weight_kg)"),
        ("ton-expr", "arithmetic", f"select count(*) from {M} where weight_kg/1000>=31.9", (f"+{M}(weight_kg)", f"select count(*) from {M} where weight_kg>=31900")),
        ("kind-not", "negation", f"select id, block from {M} where move_kind not in ('IN','OUT','SHIFT') and moved_at>='2025-11-01' order by id",
         (f"+{M}(move_kind, moved_at)", f"select id, block from {M} where move_kind='DAMAGE' and moved_at>='2025-11-01' order by id")),
        ("day-compare-union", "union", f"select id, cntr_no from {M} where date(moved_at)='2025-05-05' and move_kind='DAMAGE' union select id, cntr_no from {M} where date(moved_at)='2025-05-06' and move_kind='DAMAGE' order by id",
         f"select id, cntr_no from {M} where moved_at>='2025-05-05' and moved_at<'2025-05-07' and move_kind='DAMAGE' order by id"),
        ("vessel-top", "top-n", f"select vessel_id, count(*) n from {M} where cast(moved_at as date)>='2025-12-10' group by vessel_id order by n desc, vessel_id limit 10",
         f"select vessel_id, count(*) n from {M} where moved_at>='2025-12-10' group by vessel_id order by n desc, vessel_id limit 10"),
        ("cntr-distinct", "count-distinct", f"select count(distinct cntr_no) from {M} where date(moved_at) between '2025-08-01' and '2025-08-07'",
         f"select count(distinct cntr_no) from {M} where moved_at>='2025-08-01' and moved_at<'2025-08-08'"),
        ("having-vessel", "having-instead-of-where", f"select vessel_id, {agg} from {M} group by vessel_id having vessel_id in (400,401) order by vessel_id",
         f"select vessel_id, {agg} from {M} where vessel_id in (400,401) group by vessel_id order by vessel_id"),
        ("cntr-window", "window-filter-outside", f"select * from (select id, cntr_no, moved_at, lag(block) over (partition by cntr_no order by moved_at, id) prev_block from {M}) t where t.cntr_no='MSKU0000099' order by moved_at, id",
         f"select id, cntr_no, moved_at, lag(block) over (partition by cntr_no order by moved_at, id) prev_block from {M} where cntr_no='MSKU0000099' order by moved_at, id"),
        ("vessel-outer", "predicate-outside", f"select * from (select vessel_id, move_kind, count(*) n from {M} group by vessel_id, move_kind) t where t.vessel_id=55 order by move_kind",
         f"select vessel_id, move_kind, count(*) n from {M} where vessel_id=55 group by vessel_id, move_kind order by move_kind"),
        ("vessel-last", "correlated-latest", f"select v.id, (select max(m.moved_at) from {M} m where m.vessel_id+0=v.id) last_at from {V} v where v.id<=4 order by v.id",
         f"select v.id, (select max(m.moved_at) from {M} m where m.vessel_id=v.id) last_at from {V} v where v.id<=4 order by v.id"),
        ("join-unused", "unneeded-join", f"select count(*), sum(m.weight_kg) from {M} m left join {V} v on v.id=m.vessel_id where m.moved_at>='2025-11-25'",
         f"select {agg} from {M} where moved_at>='2025-11-25'"),
        ("flag-moves", "missing-index", f"select m.id, m.cntr_no from {V} v join {M} m on m.vessel_id=v.id where v.flag_cd='MT' and m.moved_at>='2025-12-25' order by m.id",
         f"+{M}(moved_at, vessel_id, cntr_no)"),
        ("deep-moves", "deep-offset", f"select id, cntr_no, block, weight_kg from {M} order by moved_at, id limit 20 offset 900000",
         f"select m.id, m.cntr_no, m.block, m.weight_kg from (select id from {M} order by moved_at, id limit 20 offset 900000) k join {M} m on m.id=k.id order by m.moved_at, m.id"),
        ("booking-num", "function-on-indexed", f"select id, eta, teu from {B} where substr(booking_no,3)='000123456'", f"select id, eta, teu from {B} where booking_no='BK000123456'"),
        ("eta-month", "date-part", f"select pod, sum(teu) from {B} where extract(year from eta)=2025 and extract(month from eta)=10 group by pod order by pod",
         f"select pod, sum(teu) from {B} where eta>='2025-10-01' and eta<'2025-11-01' group by pod order by pod"),
        ("eta-window", "date-arithmetic", my(f"select id, booking_no from {B} where datediff(eta,'2025-06-01') between 0 and 2 and pod='CLVAP' order by id", f"select id, booking_no from {B} where eta-date '2025-06-01' between 0 and 2 and pod='CLVAP' order by id"),
         f"select id, booking_no from {B} where eta between '2025-06-01' and '2025-06-03' and pod='CLVAP' order by id", f"+{B}(pod, eta)"),
        ("shipper-str", "cast-column", f"select id, eta, teu from {B} where concat(shipper_id,'')='15000' order by eta, id", f"select id, eta, teu from {B} where shipper_id=15000 order by eta, id"),
        ("pod-big", "composite", f"select id, booking_no, teu from {B} where pod='CLVAP' and teu>=30 order by teu desc, id limit 30", f"+{B}(pod, teu)"),
    ])


def farm():
    D, R, A = "device", "reading", "alarm"
    agg = "count(*), avg(val), max(val)"
    return build("farm", [
        ("day-read", "time-boundary", f"select {agg} from {R} where date(read_at)='2025-01-15'", f"select {agg} from {R} where read_at>='2025-01-15' and read_at<'2025-01-16'"),
        ("hour-read", "time-boundary", both(f"select {agg} from {R} where {{}}", fmt("read_at", ("%Y%m%d%H", "YYYYMMDDHH24"), "2025042113")),
         f"select {agg} from {R} where read_at>='2025-04-21 13:00:00' and read_at<'2025-04-21 14:00:00'"),
        ("minute-ago", "date-arithmetic", my(f"select {agg} from {R} where timestampdiff(hour, read_at, '2025-12-30 00:00:00')<12", f"select {agg} from {R} where extract(epoch from timestamp '2025-12-30 00:00:00'-read_at)<43200"),
         f"select {agg} from {R} where read_at>'2025-12-29 12:00:00'"),
        ("kst-read", "timezone-shift", my(f"select {agg} from {R} where date(read_at + interval 9 hour)='2025-10-10'", f"select {agg} from {R} where date(read_at + interval '9 hour')='2025-10-10'"),
         f"select {agg} from {R} where read_at>='2025-10-09 15:00:00' and read_at<'2025-10-10 15:00:00'"),
        ("month-quality", "date-part", f"select quality, count(*) from {R} where extract(year from read_at)=2025 and extract(month from read_at)=6 group by quality order by quality",
         f"select quality, count(*) from {R} where read_at>='2025-06-01' and read_at<'2025-07-01' group by quality order by quality"),
        ("device-str", "cast-column", f"select {agg} from {R} where concat(device_id,'')='1500'", f"select {agg} from {R} where device_id=1500"),
        ("device-math", "arithmetic-on-key", f"select read_at, val from {R} where device_id-1000=1 order by read_at desc, id desc limit 30",
         f"select read_at, val from {R} where device_id=1001 order by read_at desc, id desc limit 30"),
        ("device-day", "composite", f"select read_at, val from {R} where device_id=42 and date(read_at)>='2025-12-01' order by read_at, id",
         f"select read_at, val from {R} where device_id=42 and read_at>='2025-12-01' order by read_at, id"),
        ("serial-join", "join", my(f"select count(*), avg(r.val) from {D} d join {R} r on r.device_id=d.id where lower(d.serial_cd)='sn00000321'", f"select count(*), avg(r.val) from {D} d join {R} r on r.device_id=d.id where lower(d.serial_cd)='sn00000321'"),
         f"select count(*), avg(r.val) from {D} d join {R} r on r.device_id=d.id where d.serial_cd='SN00000321'"),
        ("bad-quality", "rare-status", f"select device_id, read_at, val from {R} where quality=3 order by read_at desc, id desc limit 40", f"+{R}(quality, read_at)"),
        ("bad-recent", "rare-status", f"select id, device_id from {R} where quality>=2 and read_at>='2025-12-15' order by id", f"+{R}(read_at, quality, device_id)"),
        ("val-high", "missing-index", f"select device_id, val, read_at from {R} where val>=99.99 order by read_at, id limit 50", f"+{R}(val, read_at)"),
        ("val-scale", "arithmetic", f"select count(*) from {R} where val*10>=999", (f"+{R}(val)", f"select count(*) from {R} where val>=99.9")),
        ("val-abs", "function-on-unindexed", f"select count(*) from {R} where abs(val-50)<0.05", (f"+{R}(val)", f"select count(*) from {R} where val>49.95 and val<50.05")),
        ("two-days", "or-same-column", f"select count(*), max(val) from {R} where date(read_at)='2025-02-01' or date(read_at)='2025-03-01'",
         f"select count(*), max(val) from {R} where (read_at>='2025-02-01' and read_at<'2025-02-02') or (read_at>='2025-03-01' and read_at<'2025-03-02')"),
        ("daily-group", "having-instead-of-where", f"select date(read_at) d, count(*) from {R} group by date(read_at) having date(read_at)>='2025-12-27' order by d",
         f"select date(read_at) d, count(*) from {R} where read_at>='2025-12-27' group by date(read_at) order by d"),
        ("device-outer", "predicate-outside", f"select * from (select device_id, quality, count(*) n from {R} group by device_id, quality) t where t.device_id=9999 order by quality",
         f"select device_id, quality, count(*) n from {R} where device_id=9999 group by device_id, quality order by quality"),
        ("device-lag", "window-filter-outside", f"select * from (select device_id, read_at, val-lag(val) over (partition by device_id order by read_at, id) diff from {R}) t where t.device_id=123 order by read_at",
         f"select device_id, read_at, val-lag(val) over (partition by device_id order by read_at, id) diff from {R} where device_id=123 order by read_at"),
        ("farm-latest", "correlated-latest", f"select d.id, (select r.val from {R} r where concat(r.device_id,'')=concat(d.id,'') order by r.read_at desc, r.id desc limit 1) val from {D} d where d.id<=3 order by d.id",
         f"select d.id, (select r.val from {R} r where r.device_id=d.id order by r.read_at desc, r.id desc limit 1) val from {D} d where d.id<=3 order by d.id"),
        ("farm-sum", "derived-aggregate-all", f"select d.serial_cd, t.m from {D} d join (select device_id, max(val) m from {R} group by device_id) t on t.device_id=d.id where d.farm_id=7 order by d.serial_cd",
         f"select d.serial_cd, max(r.val) m from {D} d join {R} r on r.device_id=d.id where d.farm_id=7 group by d.serial_cd order by d.serial_cd"),
        ("silent", "anti-join", f"select d.id from {D} d left join {R} r on r.device_id=d.id and date(r.read_at)>='2025-12-30' where d.id<=200 and r.id is null order by d.id",
         f"select d.id from {D} d where d.id<=200 and not exists (select 1 from {R} r where r.device_id=d.id and r.read_at>='2025-12-30') order by d.id"),
        ("top-device", "top-n", f"select device_id, max(val) m from {R} where concat(date(read_at),'')='2025-09-01' group by device_id order by m desc, device_id limit 10",
         f"select device_id, max(val) m from {R} where read_at>='2025-09-01' and read_at<'2025-09-02' group by device_id order by m desc, device_id limit 10"),
        ("deep-read", "deep-offset", f"select id, device_id, val from {R} order by read_at desc, id desc limit 10 offset 1000000",
         f"select r.id, r.device_id, r.val from (select id from {R} order by read_at desc, id desc limit 10 offset 1000000) k join {R} r on r.id=k.id order by r.read_at desc, r.id desc"),
        ("join-unused", "unneeded-join", f"select count(*), avg(r.val) from {R} r left join {D} d on d.id=r.device_id where r.read_at>='2025-12-10'",
         f"select count(*), avg(val) from {R} where read_at>='2025-12-10'"),
        ("co2-recent", "missing-index", f"select r.id, r.val from {D} d join {R} r on r.device_id=d.id where d.kind='CO2' and r.read_at>='2025-12-29' order by r.id",
         f"+{D}(kind)", f"+{R}(read_at, device_id, val)"),
        ("alarm-open", "null-column", f"select id, device_id, raised_at from {A} where cleared_at is null and level=5 order by raised_at, id limit 50", f"+{A}(cleared_at, level, raised_at)"),
        ("alarm-open-cnt", "coalesce-filter", f"select level, count(*) from {A} where coalesce(cleared_at,'9999-12-31')>='9999-12-31' group by level order by level",
         (f"+{A}(cleared_at, level)", f"select level, count(*) from {A} where cleared_at is null group by level order by level")),
        ("alarm-memo", "missing-index", f"select id, device_id from {A} where memo='eco max 1234' order by id", f"+{A}(memo)"),
        ("alarm-long", "column-arithmetic", my(f"select count(*) from {A} where timestampdiff(day, raised_at, cleared_at)>=300 and date(raised_at)>='2025-01-01'", f"select count(*) from {A} where extract(day from cleared_at-raised_at)>=300 and date(raised_at)>='2025-01-01'"),
         my(f"select count(*) from {A} where timestampdiff(day, raised_at, cleared_at)>=300 and raised_at>='2025-01-01'", f"select count(*) from {A} where extract(day from cleared_at-raised_at)>=300 and raised_at>='2025-01-01'"),
         f"+{A}(raised_at, cleared_at)"),
        ("alarm-device", "function-on-indexed", f"select level, count(*) from {A} where concat(device_id,'')='2' group by level order by level",
         f"select level, count(*) from {A} where device_id=2 group by level order by level"),
        ("alarm-day", "time-boundary", f"select count(*) from {A} where date(raised_at)='2025-05-30'", f"select count(*) from {A} where raised_at>='2025-05-30' and raised_at<'2025-05-31'"),
        ("alarm-deep", "deep-offset", f"select id, device_id, level, memo from {A} order by raised_at desc, id desc limit 20 offset 300000",
         f"select a.id, a.device_id, a.level, a.memo from (select id from {A} order by raised_at desc, id desc limit 20 offset 300000) k join {A} a on a.id=k.id order by a.raised_at desc, a.id desc"),
    ])


def cinema():
    T, S, M = "ticket", "screening", "member"
    agg = "count(*), sum(price)"
    return build("cinema", [
        ("sold-day", "time-boundary", f"select channel, {agg} from {T} where date(sold_at)='2025-12-25' group by channel order by channel",
         f"select channel, {agg} from {T} where sold_at>='2025-12-25' and sold_at<'2025-12-26' group by channel order by channel"),
        ("sold-ym", "string-date", both(f"select {agg} from {T} where {{}}", fmt("sold_at", YM, "202501")), f"select {agg} from {T} where sold_at>='2025-01-01' and sold_at<'2025-02-01'"),
        ("sold-md", "date-part", f"select {agg} from {T} where extract(year from sold_at)=2025 and extract(month from sold_at)=5 and extract(day from sold_at)=5",
         f"select {agg} from {T} where sold_at>='2025-05-05' and sold_at<'2025-05-06'"),
        ("sold-since", "date-arithmetic", my(f"select {agg} from {T} where datediff('2025-12-30', sold_at)<=2", f"select {agg} from {T} where date '2025-12-30'-date(sold_at)<=2"),
         f"select {agg} from {T} where sold_at>='2025-12-28'"),
        ("sold-shift", "date-arithmetic", my(f"select count(*) from {T} where date_add(sold_at, interval 14 day)>='2025-12-31'", f"select count(*) from {T} where sold_at + interval '14 day'>=timestamp '2025-12-31'"),
         f"select count(*) from {T} where sold_at>='2025-12-17'"),
        ("screening-str", "cast-column", f"select seat, price from {T} where concat(screening_id,'')='777' order by seat, id", f"select seat, price from {T} where screening_id=777 order by seat, id"),
        ("seat-taken", "function-on-indexed", my(f"select id, member_id from {T} where concat(screening_id,'-',seat)='500-C7' order by id", f"select id, member_id from {T} where concat(screening_id,'-',seat)='500-C7' order by id"),
         f"select id, member_id from {T} where screening_id=500 and seat='C7' order by id"),
        ("screening-math", "arithmetic-on-key", f"select count(*), sum(price) from {T} where screening_id*5=5000", f"select {agg} from {T} where screening_id=1000"),
        ("member-math", "arithmetic-on-key", f"select id, screening_id, seat from {T} where member_id+0=12 order by id desc limit 20", f"select id, screening_id, seat from {T} where member_id=12 order by id desc limit 20"),
        ("member-year", "composite", my(f"select {agg} from {T} where member_id=1 and year(sold_at)=2025", f"select {agg} from {T} where member_id=1 and extract(year from sold_at)=2025"),
         f"select {agg} from {T} where member_id=1 and sold_at>='2025-01-01' and sold_at<'2026-01-01'", f"+{T}(member_id, sold_at, price)"),
        ("refund-day", "null-column", f"select count(*), sum(price) from {T} where date(refunded_at)='2025-07-17'",
         (f"+{T}(refunded_at, price)", f"select count(*), sum(price) from {T} where refunded_at>='2025-07-17' and refunded_at<'2025-07-18'")),
        ("refund-recent", "null-column", f"select id, screening_id, price from {T} where refunded_at is not null order by refunded_at desc, id desc limit 30", f"+{T}(refunded_at)"),
        ("group-sales", "rare-status", f"select id, screening_id, seat, sold_at from {T} where channel='GROUP' order by sold_at desc, id desc limit 40", f"+{T}(channel, sold_at)"),
        ("premium", "missing-index", f"select channel, count(*) from {T} where price=25000 and sold_at>='2025-10-01' group by channel order by channel", f"+{T}(price, sold_at, channel)"),
        ("price-expr", "arithmetic", f"select count(*) from {T} where price*1.1>27000 and sold_at>='2025-12-01'", f"+{T}(price, sold_at)",
         f"select count(*) from {T} where price=25000 and sold_at>='2025-12-01'"),
        ("guest-recent", "coalesce-filter", f"select count(*) from {T} where coalesce(member_id,0)=0 and date(sold_at)='2025-11-11'",
         f"select count(*) from {T} where member_id is null and sold_at>='2025-11-11' and sold_at<'2025-11-12'"),
        ("day-pivot", "pivot-case", f"select sum(case when channel='APP' then 1 else 0 end), sum(case when channel='WEB' then 1 else 0 end) from {T} where date(sold_at)='2025-08-08'",
         f"select sum(case when channel='APP' then 1 else 0 end), sum(case when channel='WEB' then 1 else 0 end) from {T} where sold_at>='2025-08-08' and sold_at<'2025-08-09'"),
        ("cte-screen", "predicate-outside", f"with t as (select screening_id, channel, count(*) n from {T} group by screening_id, channel) select * from t where screening_id=2500 order by channel",
         f"select screening_id, channel, count(*) n from {T} where screening_id=2500 group by screening_id, channel order by channel"),
        ("member-window", "window-filter-outside", f"select * from (select member_id, sold_at, row_number() over (partition by member_id order by sold_at desc, id desc) rn from {T}) t where t.member_id=33 and t.rn<=3 order by rn",
         f"select * from (select member_id, sold_at, row_number() over (partition by member_id order by sold_at desc, id desc) rn from {T} where member_id=33) t where t.rn<=3 order by rn"),
        ("top-screening", "top-n", f"select screening_id, sum(price) v from {T} where date(sold_at)>='2025-12-20' group by screening_id order by v desc, screening_id limit 10",
         f"select screening_id, sum(price) v from {T} where sold_at>='2025-12-20' group by screening_id order by v desc, screening_id limit 10"),
        ("buyers", "count-distinct", f"select count(distinct member_id) from {T} where substr(cast(sold_at as char(19)),1,7)='2025-04'",
         f"select count(distinct member_id) from {T} where sold_at>='2025-04-01' and sold_at<'2025-05-01'"),
        ("having-screen", "having-instead-of-where", f"select screening_id, {agg} from {T} group by screening_id having screening_id in (10,20,30) order by screening_id",
         f"select screening_id, {agg} from {T} where screening_id in (10,20,30) group by screening_id order by screening_id"),
        ("deep-ticket", "deep-offset", f"select id, screening_id, seat, price from {T} order by sold_at, id limit 25 offset 800000",
         f"select t.id, t.screening_id, t.seat, t.price from (select id from {T} order by sold_at, id limit 25 offset 800000) k join {T} t on t.id=k.id order by t.sold_at, t.id"),
        ("join-unused", "unneeded-join", f"select count(*), sum(t.price) from {T} t left join {M} m on m.id=t.member_id where t.sold_at>='2025-12-05'",
         f"select {agg} from {T} where sold_at>='2025-12-05'"),
        ("movie-sales", "join", f"select count(*), sum(t.price) from {S} s join {T} t on t.screening_id=s.id where concat(s.movie_id,'')='1500'",
         f"select count(*), sum(t.price) from {S} s join {T} t on t.screening_id=s.id where s.movie_id=1500"),
        ("movie-day", "join", f"select s.id, count(t.id) from {S} s left join {T} t on t.screening_id=s.id where date(s.starts_at)='2025-12-24' group by s.id order by s.id",
         f"select s.id, count(t.id) from {S} s left join {T} t on t.screening_id=s.id where s.starts_at>='2025-12-24' and s.starts_at<'2025-12-25' group by s.id order by s.id"),
        ("screen-slot", "missing-index", f"select id, movie_id, starts_at from {S} where screen_id=77 and starts_at>='2025-10-01' order by starts_at, id", f"+{S}(screen_id, starts_at)"),
        ("screen-count", "scalar-subquery", f"select s.id, (select count(*) from {T} t where t.screening_id+0=s.id) n from {S} s where s.id<=4 order by s.id",
         f"select s.id, (select count(*) from {T} t where t.screening_id=s.id) n from {S} s where s.id<=4 order by s.id"),
        ("empty-screens", "not-in", f"select id from {S} where id<=3000 and id not in (select screening_id from {T} where channel='GROUP') order by id",
         f"select s.id from {S} s where s.id<=3000 and not exists (select 1 from {T} t where t.screening_id=s.id and t.channel='GROUP') order by s.id"),
        ("member-sum", "derived-aggregate-all", f"select m.email, t.v from {M} m join (select member_id, sum(price) v from {T} group by member_id) t on t.member_id=m.id where m.email='fan900@box0.test'",
         f"select m.email, sum(t.price) v from {M} m join {T} t on t.member_id=m.id where m.email='fan900@box0.test' group by m.email"),
        ("email-lower", "function-on-indexed", f"select id, points from {M} where upper(email)='FAN12345@BOX15.TEST'", my(f"select id, points from {M} where email='FAN12345@BOX15.TEST'", f"select id, points from {M} where email='fan12345@box15.test'")),
        ("mobile-dash", "function-on-indexed", f"select id, email from {M} where concat(substr(mobile,1,3),'-',substr(mobile,4,4),'-',substr(mobile,8))='010-0000-5300' order by id",
         f"select id, email from {M} where mobile='01000005300' order by id"),
        ("points-top", "missing-index", f"select id, email, points from {M} order by points desc, id limit 20", f"+{M}(points)"),
    ])


def day_range(column, first, after):
    return f"{column}>='{first}' and {column}<'{after}'"


def text_day(head, column, day, after, tail=""):
    """문자열로 바꾼 날짜 비교와 범위 정답안 한 쌍"""
    return (my(f"{head} where date_format({column},'%d/%m/%Y')='{day[8:]}/{day[5:7]}/{day[:4]}'{tail}",
               f"{head} where to_char({column},'DD/MM/YYYY')='{day[8:]}/{day[5:7]}/{day[:4]}'{tail}"),
            f"{head} where {day_range(column, day, after)}{tail}")


def more_payroll():
    S = "payslip"
    return build("payroll", [
        ("paid-dmy", "string-date", *text_day(f"select count(*), sum(deduct_amt) from {S}", "paid_at", "2025-02-25", "2025-02-26")),
        ("paid-two", "or-same-column", f"select count(*) from {S} where date(paid_at)='2025-05-25' or date(paid_at)='2025-07-25'",
         f"select count(*) from {S} where (paid_at>='2025-05-25' and paid_at<'2025-05-26') or (paid_at>='2025-07-25' and paid_at<'2025-07-26')"),
        ("ym-between-str", "cast-column", f"select status_cd, sum(base_amt) from {S} where concat(pay_ym,'') between '202504' and '202505' group by status_cd order by status_cd",
         f"select status_cd, sum(base_amt) from {S} where pay_ym between 202504 and 202505 group by status_cd order by status_cd"),
        ("ym-distinct", "count-distinct", f"select count(distinct employee_id) from {S} where mod(pay_ym,100)=6 and status_cd='H'",
         f"select count(distinct employee_id) from {S} where pay_ym=202506 and status_cd='H'", f"+{S}(status_cd, pay_ym, employee_id)"),
        ("deduct-top", "missing-index", f"select employee_id, pay_ym, deduct_amt from {S} order by deduct_amt desc, id limit 15", f"+{S}(deduct_amt)"),
    ])


def more_custody():
    T, P = "sec_trade", "position_snap"
    return build("custody", [
        ("trade-dmy", "string-date", *text_day(f"select count(*), sum(qty) from {T}", "ordered_at", "2025-03-14", "2025-03-15")),
        ("trade-week", "date-part", my(f"select side, count(*) from {T} where yearweek(ordered_at,3)=202540 group by side order by side",
                                       f"select side, count(*) from {T} where to_char(ordered_at,'IYYYIW')='202540' group by side order by side"),
         f"select side, count(*) from {T} where ordered_at>='2025-09-29' and ordered_at<'2025-10-06' group by side order by side"),
        ("isin-strip", "concat-match", f"select count(*), max(price) from {T} where concat(substr(isin,1,3),'-',substr(isin,4))='KR7-000000042'",
         f"select count(*), max(price) from {T} where isin='KR7000000042'"),
        ("acct-in-str", "cast-column", f"select id, qty from {T} where concat(account_id,'') in ('70000','70001','70002') order by id",
         f"select id, qty from {T} where account_id in (70000,70001,70002) order by id"),
        ("snap-qtr", "date-part", my(f"select count(*), sum(qty) from {P} where quarter(snap_on)=1 and year(snap_on)=2025",
                                     f"select count(*), sum(qty) from {P} where extract(quarter from snap_on)=1 and extract(year from snap_on)=2025"),
         f"select count(*), sum(qty) from {P} where snap_on>='2025-01-01' and snap_on<'2025-04-01'"),
    ])


def more_invoice():
    T = "tax_invoice"
    return build("invoice", [
        ("issued-dmy", "string-date", *text_day(f"select count(*), sum(tax_amt) from {T}", "issued_at", "2025-06-18", "2025-06-19")),
        ("issued-add", "date-arithmetic", my(f"select count(*) from {T} where date_add(issued_at, interval 1 month)>='2026-01-15'",
                                             f"select count(*) from {T} where issued_at + interval '1 month'>=timestamp '2026-01-15'"),
         f"select count(*) from {T} where issued_at>='2025-12-15'"),
        ("issued-unix", "epoch-time", my(f"select count(*) from {T} where to_days(issued_at)=to_days('2025-07-21')",
                                         f"select count(*) from {T} where issued_at::date - date '2025-07-21'=0"),
         f"select count(*) from {T} where issued_at>='2025-07-21' and issued_at<'2025-07-22'"),
        ("no-between-substr", "function-on-indexed", f"select count(*), sum(supply_amt) from {T} where substr(issue_no,1,6)='202402'",
         f"select count(*), sum(supply_amt) from {T} where issue_no>='202402' and issue_no<'202403'"),
        ("buyer-distinct", "count-distinct", f"select count(distinct buyer_id) from {T} where extract(year from issued_at)=2025 and extract(month from issued_at)=8",
         f"select count(distinct buyer_id) from {T} where issued_at>='2025-08-01' and issued_at<'2025-09-01'"),
    ])


def more_p2p():
    I, R = "invest", "repay"
    return build("p2p", [
        ("invest-dmy", "string-date", *text_day(f"select count(*), sum(amt) from {I}", "invested_at", "2025-09-09", "2025-09-10")),
        ("invest-hour", "time-boundary", my(f"select count(*), sum(amt) from {I} where date_format(invested_at,'%Y%m%d%H')='2025040414'",
                                            f"select count(*), sum(amt) from {I} where to_char(invested_at,'YYYYMMDDHH24')='2025040414'"),
         f"select count(*), sum(amt) from {I} where invested_at>='2025-04-04 14:00:00' and invested_at<'2025-04-04 15:00:00'"),
        ("invest-week", "date-part", my(f"select canceled, count(*) from {I} where yearweek(invested_at,3)=202510 group by canceled order by canceled",
                                        f"select canceled, count(*) from {I} where to_char(invested_at,'IYYYIW')='202510' group by canceled order by canceled"),
         f"select canceled, count(*) from {I} where invested_at>='2025-03-03' and invested_at<'2025-03-10' group by canceled order by canceled"),
        ("due-ym-group", "having-instead-of-where", f"select floor(due_ymd/100) ym, sum(principal) from {R} group by floor(due_ymd/100) having floor(due_ymd/100)=202512",
         f"select floor(due_ymd/100) ym, sum(principal) from {R} where due_ymd between 20251201 and 20251231 group by floor(due_ymd/100)"),
        ("due-loan-count", "count-distinct", f"select count(distinct loan_id) from {R} where left(concat(due_ymd,''),4)='2024' and paid_ymd is null",
         f"select count(distinct loan_id) from {R} where due_ymd between 20240101 and 20241231 and paid_ymd is null", f"+{R}(paid_ymd, due_ymd, loan_id)"),
    ])


def more_lab():
    O, R = "lab_order", "lab_result"
    return build("lab", [
        ("order-dmy", "string-date", *text_day(f"select count(*), sum(urgent) from {O}", "ordered_at", "2025-10-20", "2025-10-21")),
        ("order-md", "date-part", f"select count(*) from {O} where extract(month from ordered_at)=1 and extract(day from ordered_at)=2 and extract(year from ordered_at)=2025",
         f"select count(*) from {O} where ordered_at>='2025-01-02' and ordered_at<'2025-01-03'"),
        ("result-dmy", "string-date", *text_day(f"select count(*), max(val) from {R}", "reported_at", "2025-04-17", "2025-04-18")),
        ("result-since", "date-arithmetic", my(f"select flag, count(*) from {R} where datediff('2025-12-30',reported_at)<=2 group by flag order by flag",
                                               f"select flag, count(*) from {R} where date '2025-12-30'-date(reported_at)<=2 group by flag order by flag"),
         f"select flag, count(*) from {R} where reported_at>='2025-12-28' group by flag order by flag"),
        ("result-order-str", "cast-column", f"select item_cd, val, flag from {R} where concat(order_id,'')='1234567' order by item_cd, id",
         f"select item_cd, val, flag from {R} where order_id=1234567 order by item_cd, id"),
    ])


def more_harbor():
    M, B = "cntr_move", "booking"
    return build("harbor", [
        ("move-dmy", "string-date", *text_day(f"select count(*), sum(weight_kg) from {M}", "moved_at", "2025-09-23", "2025-09-24")),
        ("move-week", "date-part", my(f"select move_kind, count(*) from {M} where yearweek(moved_at,3)=202520 group by move_kind order by move_kind",
                                      f"select move_kind, count(*) from {M} where to_char(moved_at,'IYYYIW')='202520' group by move_kind order by move_kind"),
         f"select move_kind, count(*) from {M} where moved_at>='2025-05-12' and moved_at<'2025-05-19' group by move_kind order by move_kind"),
        ("cntr-in-upper", "function-on-indexed", f"select id, move_kind from {M} where concat(cntr_no,'') in ('MSKU0000001','HDMU0000002') order by id",
         f"select id, move_kind from {M} where cntr_no in ('MSKU0000001','HDMU0000002') order by id"),
        ("vessel-pair", "or-same-column", f"select count(*), max(weight_kg) from {M} where vessel_id+0=200 or vessel_id+0=201",
         f"select count(*), max(weight_kg) from {M} where vessel_id in (200,201)"),
        ("booking-count", "function-on-indexed", f"select count(*), sum(teu) from {B} where concat(eta,'') like '2025-02%'",
         f"select count(*), sum(teu) from {B} where eta>='2025-02-01' and eta<'2025-03-01'"),
    ])


def more_farm():
    R, A = "reading", "alarm"
    return build("farm", [
        ("read-dmy", "string-date", *text_day(f"select count(*), avg(val) from {R}", "read_at", "2025-08-31", "2025-09-01")),
        ("read-week", "date-part", my(f"select quality, count(*) from {R} where yearweek(read_at,3)=202545 group by quality order by quality",
                                      f"select quality, count(*) from {R} where to_char(read_at,'IYYYIW')='202545' group by quality order by quality"),
         f"select quality, count(*) from {R} where read_at>='2025-11-03' and read_at<'2025-11-10' group by quality order by quality"),
        ("read-devices", "count-distinct", f"select count(distinct device_id) from {R} where cast(read_at as date)='2025-11-30'",
         f"select count(distinct device_id) from {R} where read_at>='2025-11-30' and read_at<'2025-12-01'"),
        ("read-like", "string-date", my(f"select count(*), min(val) from {R} where read_at like '2025-07-04%'", f"select count(*), min(val) from {R} where cast(read_at as text) like '2025-07-04%'"),
         f"select count(*), min(val) from {R} where read_at>='2025-07-04' and read_at<'2025-07-05'"),
        ("alarm-dmy", "string-date", *text_day(f"select count(*), max(level) from {A}", "raised_at", "2025-01-31", "2025-02-01")),
    ])


def more_cinema():
    T = "ticket"
    return build("cinema", [
        ("sold-dmy", "string-date", *text_day(f"select count(*), sum(price) from {T}", "sold_at", "2025-11-29", "2025-11-30")),
        ("sold-week", "date-part", my(f"select channel, count(*) from {T} where yearweek(sold_at,3)=202515 group by channel order by channel",
                                      f"select channel, count(*) from {T} where to_char(sold_at,'IYYYIW')='202515' group by channel order by channel"),
         f"select channel, count(*) from {T} where sold_at>='2025-04-07' and sold_at<'2025-04-14' group by channel order by channel"),
        ("sold-like", "string-date", my(f"select count(*), max(price) from {T} where sold_at like '2025-02-14%'", f"select count(*), max(price) from {T} where cast(sold_at as text) like '2025-02-14%'"),
         f"select count(*), max(price) from {T} where sold_at>='2025-02-14' and sold_at<'2025-02-15'"),
        ("sold-group-day", "having-instead-of-where", f"select date(sold_at) d, sum(price) from {T} group by date(sold_at) having date(sold_at)='2025-10-03'",
         f"select date(sold_at) d, sum(price) from {T} where sold_at>='2025-10-03' and sold_at<'2025-10-04' group by date(sold_at)"),
        ("screening-in-str", "cast-column", f"select screening_id, count(*) from {T} where concat(screening_id,'') in ('41','42') group by screening_id order by screening_id",
         f"select screening_id, count(*) from {T} where screening_id in (41,42) group by screening_id order by screening_id"),
    ])


def extra_payroll():
    S, E = "payslip", "employee"
    return build("payroll", [
        ("report-cte", "predicate-outside", f"with m as (select pay_ym, employee_id, base_amt+coalesce(ot_amt,0)-deduct_amt net from {S}) select count(*), sum(net) from m where concat(pay_ym,'')='202504'",
         f"select count(*), sum(base_amt+coalesce(ot_amt,0)-deduct_amt) from {S} where pay_ym=202504"),
        ("two-month-compare", "pivot-case", f"select sum(case when pay_ym=202511 then base_amt else 0 end), sum(case when pay_ym=202512 then base_amt else 0 end) from {S}",
         f"select sum(case when pay_ym=202511 then base_amt else 0 end), sum(case when pay_ym=202512 then base_amt else 0 end) from {S} where pay_ym in (202511,202512)"),
        ("hired-recent", "missing-index", f"select id, emp_no, hired_ymd from {E} where grade=4 order by hired_ymd desc, id desc limit 20", f"+{E}(grade, hired_ymd)"),
        ("dept-pay", "join", f"select e.dept_cd, sum(s.base_amt) from {E} e join {S} s on s.employee_id=e.id where e.dept_cd='D0100' and concat(s.pay_ym,'')>='202510' group by e.dept_cd",
         f"select e.dept_cd, sum(s.base_amt) from {E} e join {S} s on s.employee_id=e.id where e.dept_cd='D0100' and s.pay_ym>=202510 group by e.dept_cd"),
    ])


def extra_custody():
    T, A = "sec_trade", "sec_account"
    return build("custody", [
        ("side-pivot", "pivot-case", f"select isin, sum(case when side=1 then qty else -qty end) from {T} where date(ordered_at)='2025-12-12' group by isin order by isin limit 20",
         f"select isin, sum(case when side=1 then qty else -qty end) from {T} where ordered_at>='2025-12-12' and ordered_at<'2025-12-13' group by isin order by isin limit 20"),
        ("report-cte", "predicate-outside", f"with d as (select date(ordered_at) d, state, count(*) n from {T} group by date(ordered_at), state) select * from d where d='2025-11-05' order by state",
         f"select date(ordered_at) d, state, count(*) n from {T} where ordered_at>='2025-11-05' and ordered_at<'2025-11-06' group by date(ordered_at), state order by state"),
        ("qty-top", "missing-index", f"select id, account_id, isin, qty from {T} where side=1 order by qty desc, id limit 25", f"+{T}(side, qty)"),
        ("owner-trades", "join", f"select count(*), sum(t.qty) from {A} a join {T} t on t.account_id=a.id where concat(a.owner_name,'')='max holder 5000'",
         f"select count(*), sum(t.qty) from {A} a join {T} t on t.account_id=a.id where a.owner_name='max holder 5000'"),
    ])


def extra_invoice():
    T, C = "tax_invoice", "company"
    return build("invoice", [
        ("report-cte", "predicate-outside", f"with d as (select date(issued_at) d, status, sum(supply_amt) v from {T} group by date(issued_at), status) select * from d where d='2025-03-31' order by status",
         f"select date(issued_at) d, status, sum(supply_amt) v from {T} where issued_at>='2025-03-31' and issued_at<'2025-04-01' group by date(issued_at), status order by status"),
        ("status-str", "cast-column", f"select count(*), sum(supply_amt) from {T} where concat(status,'')='3' and issued_at>='2025-10-01'",
         (f"+{T}(status, issued_at, supply_amt)", f"select count(*), sum(supply_amt) from {T} where status=3 and issued_at>='2025-10-01'")),
        ("sector-month", "join", f"select c.sector, count(*) from {T} t join {C} c on c.id=t.supplier_id where date(t.issued_at)='2025-05-02' group by c.sector order by c.sector",
         f"select c.sector, count(*) from {T} t join {C} c on c.id=t.supplier_id where t.issued_at>='2025-05-02' and t.issued_at<'2025-05-03' group by c.sector order by c.sector"),
        ("supplier-top-tax", "missing-index", f"select id, supplier_id, tax_amt from {T} where status=2 order by tax_amt desc, id limit 20", f"+{T}(status, tax_amt)"),
    ])


def extra_p2p():
    L, I, R = "loan", "invest", "repay"
    return build("p2p", [
        ("report-cte", "predicate-outside", f"with d as (select date(invested_at) d, canceled, sum(amt) v from {I} group by date(invested_at), canceled) select * from d where d='2025-02-10' order by canceled",
         f"select date(invested_at) d, canceled, sum(amt) v from {I} where invested_at>='2025-02-10' and invested_at<'2025-02-11' group by date(invested_at), canceled order by canceled"),
        ("state-due", "join", f"select l.state, sum(r.principal) from {R} r join {L} l on l.id=r.loan_id where concat(r.due_ymd,'')='20250812' group by l.state order by l.state",
         f"select l.state, sum(r.principal) from {R} r join {L} l on l.id=r.loan_id where r.due_ymd=20250812 group by l.state order by l.state"),
        ("interest-top", "missing-index", f"select loan_id, round_no, interest from {R} where paid_ymd is null order by interest desc, id limit 20", f"+{R}(paid_ymd, interest)"),
        ("canceled-ym", "composite", my(f"select count(*), sum(amt) from {I} where canceled='Y' and month(invested_at)=4 and year(invested_at)=2025", f"select count(*), sum(amt) from {I} where canceled='Y' and extract(month from invested_at)=4 and extract(year from invested_at)=2025"),
         f"+{I}(canceled, invested_at, amt)"),
    ])


def extra_lab():
    O, R = "lab_order", "lab_result"
    return build("lab", [
        ("report-cte", "predicate-outside", f"with d as (select date(ordered_at) d, dept, count(*) n from {O} group by date(ordered_at), dept) select * from d where d='2025-09-15' order by dept",
         f"select date(ordered_at) d, dept, count(*) n from {O} where ordered_at>='2025-09-15' and ordered_at<'2025-09-16' group by date(ordered_at), dept order by dept"),
        ("urgent-day", "composite", f"select id, patient_id, barcode from {O} where concat(urgent,'')='1' and date(ordered_at)='2025-12-05' order by id",
         f"select id, patient_id, barcode from {O} where urgent=1 and ordered_at>='2025-12-05' and ordered_at<'2025-12-06' order by id"),
        ("val-top", "missing-index", f"select id, order_id, val from {R} where item_cd='L0003' order by val desc, id limit 20", f"+{R}(item_cd, val)"),
        ("dept-results", "join", f"select o.dept, count(*) from {O} o join {R} r on r.order_id=o.id where date(o.ordered_at)='2025-06-02' group by o.dept order by o.dept",
         f"select o.dept, count(*) from {O} o join {R} r on r.order_id=o.id where o.ordered_at>='2025-06-02' and o.ordered_at<'2025-06-03' group by o.dept order by o.dept"),
    ])


def extra_harbor():
    M, V = "cntr_move", "vessel"
    return build("harbor", [
        ("report-cte", "predicate-outside", f"with d as (select date(moved_at) d, move_kind, sum(weight_kg) w from {M} group by date(moved_at), move_kind) select * from d where d='2025-04-09' order by move_kind",
         f"select date(moved_at) d, move_kind, sum(weight_kg) w from {M} where moved_at>='2025-04-09' and moved_at<'2025-04-10' group by date(moved_at), move_kind order by move_kind"),
        ("in-out-pivot", "pivot-case", f"select sum(case when move_kind='IN' then 1 else 0 end), sum(case when move_kind='OUT' then 1 else 0 end) from {M} where date(moved_at)='2025-10-31'",
         f"select sum(case when move_kind='IN' then 1 else 0 end), sum(case when move_kind='OUT' then 1 else 0 end) from {M} where moved_at>='2025-10-31' and moved_at<'2025-11-01'"),
        ("damage-heavy", "missing-index", f"select id, cntr_no, weight_kg from {M} where move_kind='DAMAGE' order by weight_kg desc, id limit 20", f"+{M}(move_kind, weight_kg)"),
        ("flag-day", "join", f"select v.flag_cd, count(*) from {M} m join {V} v on v.id=m.vessel_id where date(m.moved_at)='2025-01-20' group by v.flag_cd order by v.flag_cd",
         f"select v.flag_cd, count(*) from {M} m join {V} v on v.id=m.vessel_id where m.moved_at>='2025-01-20' and m.moved_at<'2025-01-21' group by v.flag_cd order by v.flag_cd"),
    ])


def extra_farm():
    D, R, A = "device", "reading", "alarm"
    return build("farm", [
        ("report-cte", "predicate-outside", f"with d as (select date(read_at) d, quality, count(*) n from {R} group by date(read_at), quality) select * from d where d='2025-07-15' order by quality",
         f"select date(read_at) d, quality, count(*) n from {R} where read_at>='2025-07-15' and read_at<'2025-07-16' group by date(read_at), quality order by quality"),
        ("kind-day", "join", f"select d.kind, avg(r.val) from {R} r join {D} d on d.id=r.device_id where date(r.read_at)='2025-03-20' group by d.kind order by d.kind",
         f"select d.kind, avg(r.val) from {R} r join {D} d on d.id=r.device_id where r.read_at>='2025-03-20' and r.read_at<'2025-03-21' group by d.kind order by d.kind"),
        ("quality-str", "cast-column", f"select count(*), avg(val) from {R} where concat(quality,'')='3' and read_at>='2025-06-01'",
         (f"+{R}(quality, read_at, val)", f"select count(*), avg(val) from {R} where quality=3 and read_at>='2025-06-01'")),
        ("alarm-top", "missing-index", f"select id, device_id, raised_at from {A} where level=5 order by raised_at desc, id desc limit 20", f"+{A}(level, raised_at)"),
    ])


def extra_cinema():
    T, S = "ticket", "screening"
    return build("cinema", [
        ("report-cte", "predicate-outside", f"with d as (select date(sold_at) d, channel, sum(price) v from {T} group by date(sold_at), channel) select * from d where d='2025-05-17' order by channel",
         f"select date(sold_at) d, channel, sum(price) v from {T} where sold_at>='2025-05-17' and sold_at<'2025-05-18' group by date(sold_at), channel order by channel"),
        ("movie-rank", "top-n", f"select s.movie_id, count(*) n from {T} t join {S} s on s.id=t.screening_id where date(t.sold_at)='2025-09-06' group by s.movie_id order by n desc, s.movie_id limit 10",
         f"select s.movie_id, count(*) n from {T} t join {S} s on s.id=t.screening_id where t.sold_at>='2025-09-06' and t.sold_at<'2025-09-07' group by s.movie_id order by n desc, s.movie_id limit 10"),
        ("channel-str", "function-on-unindexed", f"select count(*), sum(price) from {T} where concat(channel,'')='GROUP' and sold_at>='2025-07-01'",
         (f"+{T}(channel, sold_at, price)", f"select count(*), sum(price) from {T} where channel='GROUP' and sold_at>='2025-07-01'")),
        ("seat-top", "missing-index", f"select id, screening_id, sold_at from {T} where price=25000 order by sold_at desc, id desc limit 20", f"+{T}(price, sold_at)"),
    ])


DOMAINS = {"payroll": payroll() + more_payroll() + extra_payroll(), "custody": custody() + more_custody() + extra_custody(),
           "invoice": invoice() + more_invoice() + extra_invoice(), "p2p": p2p() + more_p2p() + extra_p2p(),
           "lab": lab() + more_lab() + extra_lab(), "harbor": harbor() + more_harbor() + extra_harbor(),
           "farm": farm() + more_farm() + extra_farm(), "cinema": cinema() + more_cinema() + extra_cinema()}
