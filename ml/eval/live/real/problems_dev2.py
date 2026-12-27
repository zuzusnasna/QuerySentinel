"""개발용 새 문제(여신). 형식은 problems_dev.py와 같다. 규칙을 고치는 쪽이 봐도 된다. 아직 실측 전이다."""


def my(m, p):
    return {"mysql": m, "pg": p}


def both(index, sql):
    return (index, sql)


def span(col, start, end):
    return f"{col}>='{start}' and {col}<'{end}'"


LENDING = [
    ("apply-day", "time-boundary", "select state, count(*), sum(amount) from loan_apply where date(applied_at)='2025-03-03' group by state order by state",
     [f"select state, count(*), sum(amount) from loan_apply where {span('applied_at','2025-03-03','2025-03-04')} group by state order by state"]),
    ("apply-month", "date-part", my("select count(*), sum(amount) from loan_apply where date_format(applied_at,'%Y-%m')='2025-10'", "select count(*), sum(amount) from loan_apply where to_char(applied_at,'YYYY-MM')='2025-10'"),
     [f"select count(*), sum(amount) from loan_apply where {span('applied_at','2025-10-01','2025-11-01')}"]),
    ("apply-no-lower", "function-on-indexed", "select id, state, amount from loan_apply where lower(apply_no)='ap0000300000'", ["select id, state, amount from loan_apply where apply_no='AP0000300000'"]),
    ("apply-borrower-cast", "cast-column", my("select id, state from loan_apply where concat(borrower_id,'')='42' order by id", "select id, state from loan_apply where cast(borrower_id as text)='42' order by id"),
     ["select id, state from loan_apply where borrower_id=42 order by id"]),
    ("apply-review-queue", "missing-index", "select id, borrower_id, amount, applied_at from loan_apply where state='REVIEW' and decided_at is null order by applied_at, id limit 50", ["+loan_apply(state, decided_at, applied_at)"]),
    ("apply-low-score", "null-filter", "select id, borrower_id from loan_apply where coalesce(credit_score,0)<3 and applied_at>='2025-01-01' order by id",
     ["+loan_apply(credit_score, applied_at)"]),
    ("apply-deep", "deep-offset", "select id, apply_no, state, amount, applied_at from loan_apply order by applied_at desc, id desc limit 20 offset 90000",
     ["select a.id, a.apply_no, a.state, a.amount, a.applied_at from (select id from loan_apply order by applied_at desc, id desc limit 20 offset 90000) k join loan_apply a on a.id=k.id order by a.applied_at desc, a.id desc"]),
    ("loan-no-number", "function-on-indexed", "select id, state, principal from loan where substring(loan_no,3)='0001100000'", ["select id, state, principal from loan where loan_no='LN0001100000'"]),
    ("loan-started-year", "date-part", my("select product, count(*), sum(principal) from loan where year(started_on)=2023 group by product order by product", "select product, count(*), sum(principal) from loan where extract(year from started_on)=2023 group by product order by product"),
     [both("+loan(started_on, product, principal)", f"select product, count(*), sum(principal) from loan where {span('started_on','2023-01-01','2024-01-01')} group by product order by product")]),
    ("loan-writeoff", "missing-index", "select id, loan_no, principal from loan where state='WRITTEN_OFF' order by principal desc, id limit 30", ["+loan(state, principal)"]),
    ("loan-next-due", "scalar-subquery", "select l.id, l.loan_no, (select min(r.due_date) from repay_sched r where r.loan_id=l.id and r.paid_at is null) next_due, (select sum(r.principal_due) from repay_sched r where r.loan_id=l.id and r.paid_at is null) remain from loan l where l.borrower_id=1 order by l.id",
     ["+repay_sched(loan_id, paid_at, due_date, principal_due)"]),
    ("due-today", "time-boundary", my("select count(*), sum(principal_due+interest_due) from repay_sched where date_format(due_date,'%Y%m%d')='20251225' and paid_at is null", "select count(*), sum(principal_due+interest_due) from repay_sched where to_char(due_date,'YYYYMMDD')='20251225' and paid_at is null"),
     ["select count(*), sum(principal_due+interest_due) from repay_sched where due_date='2025-12-25' and paid_at is null"]),
    ("overdue-days", "date-arithmetic", my("select id, loan_id from repay_sched where paid_at is null and datediff('2025-12-31', due_date)>180 order by id limit 100", "select id, loan_id from repay_sched where paid_at is null and date '2025-12-31'-due_date>180 order by id limit 100"),
     ["select id, loan_id from repay_sched where paid_at is null and due_date<'2025-07-04' order by id limit 100"]),
    ("underpaid", "null-compare", "select id, loan_id, principal_due, interest_due, paid_amt from repay_sched where due_date='2025-08-25' and paid_at is not null and coalesce(paid_amt,0)<principal_due+interest_due order by id limit 100",
     ["+repay_sched(due_date, paid_at)"]),
    ("loan-paid-total", "predicate-outside", "select * from (select loan_id, sum(paid_amt) paid, count(paid_at) n from repay_sched group by loan_id) t where t.loan_id=777",
     ["select loan_id, sum(paid_amt) paid, count(paid_at) n from repay_sched where loan_id=777 group by loan_id"]),
    ("loan-paid-having", "having-instead-of-where", "select loan_id, sum(principal_due), sum(interest_due) from repay_sched group by loan_id having loan_id in (1,2,3) order by loan_id",
     ["select loan_id, sum(principal_due), sum(interest_due) from repay_sched where loan_id in (1,2,3) group by loan_id order by loan_id"]),
    ("loan-schedule-cast", "cast-column", my("select seq, due_date, paid_at from repay_sched where concat(loan_id,'')='500' order by seq", "select seq, due_date, paid_at from repay_sched where cast(loan_id as text)='500' order by seq"),
     ["select seq, due_date, paid_at from repay_sched where loan_id=500 order by seq"]),
    ("borrower-schedule-derived", "derived-aggregate-all", "select l.id, t.due from loan l join (select loan_id, sum(principal_due+interest_due) due from repay_sched where paid_at is null group by loan_id) t on t.loan_id=l.id where l.borrower_id=2 order by l.id",
     ["select l.id, sum(r.principal_due+r.interest_due) due from loan l join repay_sched r on r.loan_id=l.id and r.paid_at is null where l.borrower_id=2 group by l.id order by l.id"]),
    ("overdue-borrowers", "distinct-join", "select distinct l.id, l.loan_no from loan l join collection_log c on c.loan_id=l.id where l.borrower_id between 1 and 20 order by l.id",
     ["select l.id, l.loan_no from loan l where l.borrower_id between 1 and 20 and exists (select 1 from collection_log c where c.loan_id=l.id) order by l.id"]),
    ("collection-day", "time-boundary", "select action, count(*) from collection_log where date(acted_at)='2025-05-15' group by action order by action",
     [f"select action, count(*) from collection_log where {span('acted_at','2025-05-15','2025-05-16')} group by action order by action"]),
    ("collection-legal", "missing-index", "select id, loan_id, acted_at from collection_log where action='LEGAL' order by acted_at desc, id desc limit 30", ["+collection_log(action, acted_at)"]),
    ("collection-note", "like-scan", "select id, loan_id from collection_log where left(note,12)='eco note 123' order by id",
     [both("+collection_log(note)", "select id, loan_id from collection_log where note like 'eco note 123%' order by id")]),
    ("loan-last-contact", "correlated-latest", "select c.loan_id, c.action, c.acted_at from collection_log c join loan l on l.id=c.loan_id where l.state='OVERDUE' and c.acted_at=(select max(x.acted_at) from collection_log x where x.loan_id=c.loan_id) order by c.loan_id, c.id limit 100",
     ["+collection_log(loan_id, acted_at); +loan(state)"]),
    ("not-contacted", "not-in", "select count(*) from loan l where l.state='OVERDUE' and l.id not in (select c.loan_id from collection_log c where c.acted_at>='2025-07-01')",
     ["select count(*) from loan l where l.state='OVERDUE' and not exists (select 1 from collection_log c where c.loan_id=l.id and c.acted_at>='2025-07-01')", "+loan(state)"]),
]

DOMAINS = {"lending": LENDING}


LENDING += [
    ("apply-hour", "function-on-indexed", my("select count(*) from loan_apply where date_format(applied_at,'%Y-%m-%d %H')='2025-04-04 04'", "select count(*) from loan_apply where to_char(applied_at,'YYYY-MM-DD HH24')='2025-04-04 04'"),
     [f"select count(*) from loan_apply where {span('applied_at','2025-04-04 04:00:00','2025-04-04 05:00:00')}"]),
    ("apply-no-number", "function-on-indexed", "select id, state from loan_apply where trim(apply_no)='AP0000900000'", ["select id, state from loan_apply where apply_no='AP0000900000'"]),
    ("apply-optional", "optional-filter", "select id, state, amount from loan_apply where borrower_id=coalesce(5, borrower_id) order by applied_at desc, id desc limit 10",
     ["select id, state, amount from loan_apply where borrower_id=5 order by applied_at desc, id desc limit 10"]),
    ("apply-interval", "date-arithmetic", my("select count(*), sum(amount) from loan_apply where applied_at + interval 7 day > '2025-12-31'", "select count(*), sum(amount) from loan_apply where applied_at + interval '7 day' > '2025-12-31'"),
     ["select count(*), sum(amount) from loan_apply where applied_at > '2025-12-24'"]),
    ("apply-keyset", "keyset-pagination", "select id, applied_at from loan_apply where applied_at<'2025-05-01' or (applied_at='2025-05-01' and id<300000) order by applied_at desc, id desc limit 20",
     ["select id, applied_at from loan_apply where applied_at<='2025-05-01' and (applied_at<'2025-05-01' or id<300000) order by applied_at desc, id desc limit 20"]),
    ("apply-union-count", "union", "select id, amount from (select id, amount, borrower_id from loan_apply union all select id, amount, borrower_id from loan_apply where 1=0) t where t.borrower_id=9 order by id",
     ["select id, amount from loan_apply where borrower_id=9 order by id"]),
    ("sched-due-month", "date-part", my("select count(*), sum(interest_due) from repay_sched where year(due_date)=2025 and month(due_date)=9", "select count(*), sum(interest_due) from repay_sched where extract(year from due_date)=2025 and extract(month from due_date)=9"),
     [both("+repay_sched(due_date, interest_due)", f"select count(*), sum(interest_due) from repay_sched where {span('due_date','2025-09-01','2025-10-01')}")]),
    ("sched-window", "window-filter-outside", "select * from (select loan_id, seq, sum(principal_due) over (partition by loan_id order by seq) cum from repay_sched) t where t.loan_id=900 order by seq",
     ["select * from (select loan_id, seq, sum(principal_due) over (partition by loan_id order by seq) cum from repay_sched where loan_id=900) t order by seq"]),
    ("sched-first-unpaid", "correlated-latest", "select r.loan_id, r.seq, r.due_date from repay_sched r join loan l on l.id=r.loan_id where l.borrower_id=3 and r.paid_at is null and r.seq=(select min(x.seq) from repay_sched x where x.loan_id=r.loan_id and x.paid_at is null) order by r.loan_id",
     ["select r.loan_id, r.seq, r.due_date from repay_sched r join loan l on l.id=r.loan_id where l.borrower_id=3 and r.paid_at is null and r.seq=(select min(x.seq) from repay_sched x where x.loan_id=l.id and x.paid_at is null) order by r.loan_id"]),
    ("sched-paid-day", "null-column", "select count(*), sum(paid_amt) from repay_sched where date(paid_at)='2025-08-01'",
     [both("+repay_sched(paid_at, paid_amt)", f"select count(*), sum(paid_amt) from repay_sched where {span('paid_at','2025-08-01','2025-08-02')}")]),
    ("loan-count-join", "unneeded-join", "select count(*) from collection_log c left join loan l on l.id=c.loan_id where date(c.acted_at)>='2025-06-01'",
     ["select count(*) from collection_log where acted_at>='2025-06-01'"]),
    ("loan-contacts-scalar", "scalar-subquery", "select l.id, (select count(*) from collection_log c where c.loan_id=l.id) n, (select max(c.acted_at) from collection_log c where c.loan_id=l.id) last_at from loan l where l.borrower_id between 1 and 5 order by l.id",
     ["+collection_log(loan_id, acted_at)"]),
]
