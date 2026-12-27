"""holdout4 금융 문제 추가분. 첫 판정에서 모자란 수를 채운다. 규칙을 고치는 쪽은 열지 않는다."""


def my(m, p):
    return {"mysql": m, "pg": p}


def span(col, start, end):
    return f"{col}>='{start}' and {col}<'{end}'"


def by_day(name, select, table, col, d, nxt, rest="", tail=""):
    """date(col)=d → 반열림 구간"""
    return (name, "time-boundary", f"select {select} from {table} where date({col})='{d}'{rest} {tail}",
            [f"select {select} from {table} where {span(col, d, nxt)}{rest} {tail}"])


def by_month(name, select, table, col, ym, start, end, rest="", tail=""):
    """월 글자 비교 → 반열림 구간"""
    old = my(f"select {select} from {table} where date_format({col},'%Y-%m')='{ym}'{rest} {tail}",
             f"select {select} from {table} where to_char({col},'YYYY-MM')='{ym}'{rest} {tail}")
    return (name, "date-part", old, [f"select {select} from {table} where {span(col, start, end)}{rest} {tail}"])


def cast_eq(name, select, table, col, value, tail=""):
    """글자로 바꾼 숫자 키 비교"""
    old = my(f"select {select} from {table} where concat({col},'')='{value}' {tail}",
             f"select {select} from {table} where cast({col} as text)='{value}' {tail}")
    return (name, "cast-column", old, [f"select {select} from {table} where {col}={value} {tail}"])


COREBANK = [
    by_day("atm-day-total", "count(*), sum(amount)", "journal", "booked_at", "2025-01-02", "2025-01-03", " and txn_code='ATM'"),
    by_day("mobile-day-debit", "count(*), sum(amount)", "journal", "booked_at", "2025-05-26", "2025-05-27", " and channel='MOBILE' and drcr='D'"),
    by_day("batch-day-list", "id, acct_id, amount", "journal", "booked_at", "2025-10-25", "2025-10-26", " and channel='BATCH' and amount>1000000", "order by id"),
    by_day("day-net-by-channel", "channel, sum(case when drcr='C' then amount else -amount end)", "journal", "booked_at", "2025-11-28", "2025-11-29", "", "group by channel order by channel"),
    by_month("month-channel-count", "channel, count(*)", "journal", "booked_at", "2024-07", "2024-07-01", "2024-08-01", "", "group by channel order by channel"),
    by_month("month-large-debit", "count(*), max(amount)", "journal", "booked_at", "2025-05", "2025-05-01", "2025-06-01", " and drcr='D' and amount>=1000000"),
    by_month("month-value-credit", "count(*), sum(amount)", "journal", "value_date", "2025-07", "2025-07-01", "2025-08-01", " and drcr='C'"),
    cast_eq("acct-journal-cast", "count(*), sum(amount)", "journal", "acct_id", 8),
    cast_eq("cust-acct-cast", "id, acct_no, state", "acct", "cust_id", 5, "order by id"),
    ("journal-second-deep", "deep-offset", "select id, acct_id, amount, ref_no, booked_at from journal order by booked_at, id limit 10 offset 150000",
     ["select j.id, j.acct_id, j.amount, j.ref_no, j.booked_at from (select id from journal order by booked_at, id limit 10 offset 150000) k join journal j on j.id=k.id order by j.booked_at, j.id"]),
    ("journal-acct-join-count", "unneeded-join", "select count(*), sum(j.amount) from journal j left join acct a on a.id=j.acct_id where j.booked_at>='2025-11-01'",
     ["select count(*), sum(amount) from journal where booked_at>='2025-11-01'"]),
    ("product-cust-total", "derived-aggregate-all", "select a.id, t.n from acct a join (select acct_id, count(*) n from journal group by acct_id) t on t.acct_id=a.id where a.cust_id=6 order by a.id",
     ["select a.id, count(*) n from acct a join journal j on j.acct_id=a.id where a.cust_id=6 group by a.id order by a.id"]),
    ("value-date-recent", "date-arithmetic", my("select count(*), sum(amount) from journal where datediff('2025-12-31', value_date)<=3", "select count(*), sum(amount) from journal where date '2025-12-31'-value_date<=3"),
     ["select count(*), sum(amount) from journal where value_date>='2025-12-28'"]),
    ("ref-group-having", "having-instead-of-where", "select ref_no, count(*), sum(amount) from journal group by ref_no having ref_no in ('R00000000000049','R00000000000099') order by ref_no",
     ["select ref_no, count(*), sum(amount) from journal where ref_no in ('R00000000000049','R00000000000099') group by ref_no order by ref_no"]),
    ("ref-duplicate-or-join", "or-across-tables", "select j.id, j.amount from journal j join acct a on a.id=j.acct_id where a.acct_no='10000000700000' or j.ref_no='R00000002000000' order by j.id",
     ["select j.id, j.amount from journal j join acct a on a.id=j.acct_id where a.acct_no='10000000700000' union select j.id, j.amount from journal j join acct a on a.id=j.acct_id where j.ref_no='R00000002000000' order by id"]),
]

CARDPAY = [
    by_day("appr-day-by-state", "state, count(*)", "appr", "approved_at", "2025-01-31", "2025-02-01", "", "group by state order by state"),
    by_day("appr-day-installment", "installment, count(*), sum(amount)", "appr", "approved_at", "2025-04-25", "2025-04-26", " and state='OK'", "group by installment order by installment"),
    by_day("appr-day-top-merchant", "merchant_id, sum(amount) s", "appr", "approved_at", "2025-12-24", "2025-12-25", " and state<>'DECL'", "group by merchant_id order by s desc, merchant_id limit 10"),
    by_day("appr-day-cancel", "id, card_id, amount", "appr", "approved_at", "2025-09-25", "2025-09-26", " and state='PARTIAL'", "order by id"),
    by_month("appr-month-total", "count(*), sum(amount)", "appr", "approved_at", "2024-12", "2024-12-01", "2025-01-01"),
    by_month("appr-month-declined", "count(*), sum(amount)", "appr", "approved_at", "2025-06", "2025-06-01", "2025-07-01", " and state='DECL'"),
    by_month("settle-month-unpaid", "count(*), sum(gross)", "settle", "settle_date", "2025-03", "2025-03-01", "2025-04-01", " and paid_at is null"),
    cast_eq("card-appr-cast", "count(*), sum(amount)", "appr", "card_id", 10),
    cast_eq("settle-merchant-cast", "count(*), sum(gross), sum(fee)", "settle", "merchant_id", 3),
    cast_eq("cust-card-cast", "id, card_no, state", "card", "cust_id", 3, "order by id"),
    ("appr-month-number", "date-part", my("select count(*), sum(amount) from appr where year(approved_at)*100+month(approved_at)=202508", "select count(*), sum(amount) from appr where extract(year from approved_at)*100+extract(month from approved_at)=202508"),
     [f"select count(*), sum(amount) from appr where {span('approved_at','2025-08-01','2025-09-01')}"]),
    ("appr-recent-interval", "date-arithmetic", my("select count(*), sum(amount) from appr where approved_at + interval 1 day > '2025-12-31'", "select count(*), sum(amount) from appr where approved_at + interval '1 day' > '2025-12-31'"),
     ["select count(*), sum(amount) from appr where approved_at > '2025-12-30'"]),
    ("settle-deep", "deep-offset", "select id, merchant_id, gross, fee, settle_date from settle order by settle_date desc, id desc limit 20 offset 120000",
     ["select s.id, s.merchant_id, s.gross, s.fee, s.settle_date from (select id from settle order by settle_date desc, id desc limit 20 offset 120000) k join settle s on s.id=k.id order by s.settle_date desc, s.id desc"]),
    ("settle-unneeded-join", "unneeded-join", "select count(*), sum(s.gross) from settle s left join merchant m on m.id=s.merchant_id where s.settle_date>='2025-07-01'",
     ["select count(*), sum(gross) from settle where settle_date>='2025-07-01'"]),
    ("settle-keyset", "keyset-pagination", "select id, settle_date, gross from settle where settle_date<'2025-06-15' or (settle_date='2025-06-15' and id<1000000) order by settle_date desc, id desc limit 30",
     ["select id, settle_date, gross from settle where settle_date<='2025-06-15' and (settle_date<'2025-06-15' or id<1000000) order by settle_date desc, id desc limit 30"]),
    ("merchant-mcc-settle", "derived-aggregate-all", "select m.id, t.s from merchant m join (select merchant_id, sum(gross) s from settle group by merchant_id) t on t.merchant_id=m.id where m.mcc='5004' order by m.id",
     ["select m.id, sum(s.gross) s from merchant m join settle s on s.merchant_id=m.id where m.mcc='5004' group by m.id order by m.id"]),
]

FDS = [
    by_day("login-fail-day", "count(*), count(distinct ip)", "login_ev", "logged_at", "2025-03-03", "2025-03-04", " and success=0"),
    by_day("login-day-foreign", "id, cust_id, ip", "login_ev", "logged_at", "2025-08-18", "2025-08-19", " and country='RU'", "order by id"),
    by_day("xfer-day-hold", "count(*), sum(amount)", "xfer", "requested_at", "2025-06-30", "2025-07-01", " and state<>'DONE'"),
    by_day("xfer-day-top-sender", "from_acct, sum(amount) s", "xfer", "requested_at", "2025-10-01", "2025-10-02", "", "group by from_acct order by s desc, from_acct limit 10"),
    by_month("login-month-fail", "count(*)", "login_ev", "logged_at", "2025-02", "2025-02-01", "2025-03-01", " and success=0"),
    by_month("xfer-month-bank", "to_bank, sum(amount)", "xfer", "requested_at", "2025-04", "2025-04-01", "2025-05-01", " and state='DONE'", "group by to_bank order by to_bank"),
    cast_eq("xfer-from-cast", "count(*), sum(amount)", "xfer", "from_acct", 9),
    cast_eq("alert-cust-cast", "id, rule_code, score", "alert", "cust_id", 2, "order by id"),
    ("login-year-month-num", "date-part", my("select count(*) from login_ev where extract(year_month from logged_at)=202409 and country<>'KR'", "select count(*) from login_ev where date_part('year',logged_at)=2024 and date_part('month',logged_at)=9 and country<>'KR'"),
     [f"select count(*) from login_ev where {span('logged_at','2024-09-01','2024-10-01')} and country<>'KR'"]),
    ("login-deep", "deep-offset", "select id, cust_id, ip, success, logged_at from login_ev order by logged_at desc, id desc limit 20 offset 130000",
     ["select l.id, l.cust_id, l.ip, l.success, l.logged_at from (select id from login_ev order by logged_at desc, id desc limit 20 offset 130000) k join login_ev l on l.id=k.id order by l.logged_at desc, l.id desc"]),
    ("login-keyset", "keyset-pagination", "select id, logged_at, ip from login_ev where logged_at>'2025-05-05' or (logged_at='2025-05-05' and id>10) order by logged_at, id limit 30",
     ["select id, logged_at, ip from login_ev where logged_at>='2025-05-05' and (logged_at>'2025-05-05' or id>10) order by logged_at, id limit 30"]),
    ("xfer-recent-interval", "date-arithmetic", my("select count(*), sum(amount) from xfer where requested_at + interval 2 day >= '2025-12-31'", "select count(*), sum(amount) from xfer where requested_at + interval '2 day' >= '2025-12-31'"),
     ["select count(*), sum(amount) from xfer where requested_at >= '2025-12-29'"]),
]

BROKER = [
    by_day("trade-day-fee", "count(*), sum(fee)", "trade", "traded_at", "2025-02-14", "2025-02-15"),
    by_day("trade-day-sell", "symbol, sum(qty*price) v", "trade", "traded_at", "2025-05-30", "2025-05-31", " and side='S'", "group by symbol order by v desc, symbol limit 10"),
    by_day("trade-day-large", "id, acct_id, symbol, qty, price", "trade", "traded_at", "2025-09-09", "2025-09-10", " and qty>=900", "order by id"),
    by_day("order-day-open", "count(*), count(limit_price)", "orderbook", "ordered_at", "2025-11-11", "2025-11-12"),
    by_month("trade-month-side", "side, sum(qty)", "trade", "traded_at", "2024-05", "2024-05-01", "2024-06-01", "", "group by side order by side"),
    by_month("order-month-state", "state, count(*)", "orderbook", "ordered_at", "2025-01", "2025-01-01", "2025-02-01", "", "group by state order by state"),
    cast_eq("order-acct-cast", "count(*), count(limit_price)", "orderbook", "acct_id", 2),
    cast_eq("trade-acct-list-cast", "symbol, sum(qty)", "trade", "acct_id", 11, "group by symbol order by symbol"),
    ("trade-recent-interval", "date-arithmetic", my("select count(*), sum(qty*price) from trade where traded_at + interval 1 day > '2025-12-31'", "select count(*), sum(qty*price) from trade where traded_at + interval '1 day' > '2025-12-31'"),
     ["select count(*), sum(qty*price) from trade where traded_at > '2025-12-30'"]),
    ("order-deep", "deep-offset", "select id, acct_id, symbol, state, limit_price, ordered_at from orderbook order by ordered_at desc, id desc limit 20 offset 100000",
     ["select o.id, o.acct_id, o.symbol, o.state, o.limit_price, o.ordered_at from (select id from orderbook order by ordered_at desc, id desc limit 20 offset 100000) k join orderbook o on o.id=k.id order by o.ordered_at desc, o.id desc"]),
    ("symbol-or-acct-join", "or-across-tables", "select t.id, t.qty from trade t join holding h on h.acct_id=t.acct_id and h.symbol=t.symbol where t.acct_id=12 or h.id=400000 order by t.id",
     ["select t.id, t.qty from trade t join holding h on h.acct_id=t.acct_id and h.symbol=t.symbol where t.acct_id=12 union select t.id, t.qty from trade t join holding h on h.acct_id=t.acct_id and h.symbol=t.symbol where h.id=400000 order by id"]),
]

LIBRARY = [
    by_day("loan-day-return", "count(*), sum(fine)", "loans", "loaned_at", "2025-07-19", "2025-07-20", " and returned_at is null"),
    by_day("loan-day-top-book", "book_id, count(*) n", "loans", "loaned_at", "2024-10-10", "2024-10-11", "", "group by book_id order by n desc, book_id limit 10"),
    by_month("loan-month-fine", "count(*), sum(fine)", "loans", "loaned_at", "2025-09", "2025-09-01", "2025-10-01", " and fine>0"),
]

AIR = [
    by_day("ticket-day-checkin", "count(*), count(checked_in_at)", "tickets_air", "issued_at", "2024-06-06", "2024-06-07"),
    by_month("ticket-month-fare", "count(*), sum(fare)", "tickets_air", "issued_at", "2025-03", "2025-03-01", "2025-04-01"),
    cast_eq("flyer-ticket-cast", "count(*), sum(fare)", "tickets_air", "flyer_id", 8),
]

ESTATE = [
    by_day("views-day-source", "source, count(*)", "views_log", "viewed_at", "2025-10-31", "2025-11-01", "", "group by source order by source"),
    by_month("views-month-count", "count(*), count(distinct viewer_id)", "views_log", "viewed_at", "2024-08", "2024-08-01", "2024-09-01"),
]

ENERGY = [
    by_day("readings-day-error", "count(*), sum(kwh)", "readings", "read_at", "2024-11-11", "2024-11-12", " and quality<>'OK'"),
    by_month("readings-month-max", "max(kwh), count(*)", "readings", "read_at", "2024-03", "2024-03-01", "2024-04-01"),
    cast_eq("readings-meter-sum-cast", "count(*), sum(kwh)", "readings", "meter_id", 2500),
]

MORE = {"corebank": COREBANK, "cardpay": CARDPAY, "fds": FDS, "broker": BROKER, "library": LIBRARY, "air": AIR, "estate": ESTATE, "energy": ENERGY}
