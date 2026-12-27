"""holdout4의 금융 도메인: corebank(계좌·원장·잔액·한도), cardpay(승인·정산), fds(이상거래), broker(매매·잔고). 규칙을 고치는 쪽은 열지 않는다.

재작성이 결과를 바꾸기 쉽게 NULL, 중복 행(재시도 거래), 소수 금액, 밀리초가 있는 시각을 섞었다.
"""
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def day(rows, start="2024-01-01", days=730):
    return f"DATE({at(rows, start, days)})"


def ms(rows, start="2024-01-01", days=730):
    """밀리초가 있는 시각. 일부는 자정 정각, 일부는 23:59:59.500이다."""
    t = at(rows, start, days)
    return (f"CASE WHEN n % 997 = 0 THEN TIMESTAMP(DATE({t})) WHEN n % 991 = 0 THEN TIMESTAMP(DATE({t}), '23:59:59.500') "
            f"ELSE {t} + INTERVAL (n % 1000) * 1000 MICROSECOND END")


def money(salt, top, power=3):
    """원 단위 아래 두 자리까지 있는 금액"""
    return f"({skew(salt, top, power)} * 100 + {rnd(salt + 'c', 100)} / 100)"


COREBANK = (
    table("cust", 300_000, [
        ("cust_no", "VARCHAR(12)", "CONCAT('C', LPAD(n, 9, '0'))"),
        ("cust_name", "VARCHAR(40)", f"CONCAT('name-', {rnd('cbn', 50000)})"),
        ("birth_on", "DATE", day(300_000, "1950-01-01", 20000)),
        ("segment", "VARCHAR(8)", pick("cbs", ("MASS", 880), ("AFFLUENT", 100), ("PB", 20))),
        ("closed_at", "DATETIME NULL", nullable("cbc", 40, at(300_000, "2024-01-01", 700))),
    ], ["UNIQUE KEY uk_cust_no (cust_no)", "KEY idx_cust_birth (birth_on)"])
    + table("acct", 500_000, [
        ("cust_id", "BIGINT", skew("acc", 300000)),
        ("acct_no", "VARCHAR(20)", "CONCAT('100', LPAD(n * 7, 11, '0'))"),
        ("product", "VARCHAR(8)", pick("acp", ("DEMAND", 600), ("SAVING", 250), ("LOAN", 100), ("FX", 50))),
        ("state", "VARCHAR(8)", pick("acs", ("NORMAL", 920), ("DORMANT", 50), ("SEIZED", 3), ("CLOSED", 27))),
        ("currency", "CHAR(3)", pick("acu", ("KRW", 940), ("USD", 40), ("JPY", 20))),
        ("opened_at", "DATETIME(3)", ms(500_000, "2015-01-01", 3900)),
        ("od_limit", "DECIMAL(18,2) NULL", nullable("aco", 150, money("acl", 500000))),
    ], ["UNIQUE KEY uk_acct_no (acct_no)", "KEY idx_acct_cust (cust_id)", "KEY idx_acct_opened (opened_at)"])
    + table("journal", 3_000_000, [
        ("acct_id", "BIGINT", skew("jac", 500000, 2)),
        ("drcr", "CHAR(1)", pick("jdc", ("D", 520), ("C", 480))),
        ("amount", "DECIMAL(18,2)", money("jam", 100000, 4)),
        ("balance_after", "DECIMAL(18,2)", money("jba", 1000000, 4)),
        ("txn_code", "VARCHAR(6)", pick("jtc", ("TRF", 500), ("CARD", 300), ("ATM", 120), ("INT", 70), ("FEE", 9), ("CORR", 1))),
        ("channel", "VARCHAR(8)", pick("jch", ("MOBILE", 700), ("WEB", 180), ("BRANCH", 20), ("BATCH", 100))),
        ("ref_no", "VARCHAR(24)", "CONCAT('R', LPAD(n - IF(n % 50 = 0, 1, 0), 14, '0'))"),
        ("booked_at", "DATETIME(3)", ms(3_000_000)),
        ("value_date", "DATE", day(3_000_000)),
        ("reversed_of", "BIGINT NULL", nullable("jrv", 4, uni("jrvi", 3000000))),
        ("memo", "VARCHAR(100) NULL", nullable("jmm", 300, f"CONCAT({word('jm')}, ' memo ', n % 500)")),
    ], ["KEY idx_journal_acct (acct_id, booked_at)", "KEY idx_journal_booked (booked_at)", "KEY idx_journal_ref (ref_no)", "KEY idx_journal_value (value_date)"])
    + table("daily_bal", 2_000_000, [
        ("acct_id", "BIGINT", "1 + (n - 1) % 500000"),
        ("base_date", "DATE", "DATE('2025-12-28') + INTERVAL ((n - 1) DIV 500000) DAY"),
        ("bal", "DECIMAL(18,2)", money("dbl", 1000000, 4)),
        ("hold_amt", "DECIMAL(18,2) NULL", nullable("dbh", 60, money("dbhv", 10000))),
    ], ["KEY idx_daily_bal_acct (acct_id, base_date)", "KEY idx_daily_bal_date (base_date)"])
)

CARDPAY = (
    table("card", 300_000, [
        ("cust_id", "BIGINT", skew("kcu", 200000)),
        ("card_no", "VARCHAR(19)", "CONCAT('9410', LPAD(n * 13, 12, '0'))"),
        ("state", "VARCHAR(8)", pick("kst", ("USE", 870), ("STOP", 30), ("LOST", 10), ("EXPIRED", 90))),
        ("limit_amt", "DECIMAL(15,2)", f"{uni('klm', 200)} * 100000"),
        ("expire_ym", "CHAR(4)", f"CONCAT(LPAD(25 + {rnd('key', 6)}, 2, '0'), LPAD({uni('kem', 12)}, 2, '0'))"),
    ], ["UNIQUE KEY uk_card_no (card_no)", "KEY idx_card_cust (cust_id)"])
    + table("merchant", 50_000, [
        ("mcc", "CHAR(4)", f"LPAD(5000 + {rnd('mmc', 300)}, 4, '0')"),
        ("biz_no", "VARCHAR(12)", "CONCAT('', 1000000000 + n * 97)"),
        ("mname", "VARCHAR(60)", f"CONCAT({word('mn1')}, ' ', {word('mn2')}, ' store ', n)"),
        ("fee_rate", "DECIMAL(5,4)", f"{uni('mfr', 250)} / 10000"),
        ("closed_on", "DATE NULL", nullable("mcl", 30, day(50_000, "2024-01-01", 700))),
    ], ["UNIQUE KEY uk_merchant_biz (biz_no)", "KEY idx_merchant_mcc (mcc)"])
    + table("appr", 3_000_000, [
        ("card_id", "BIGINT", skew("pca", 300000, 2)),
        ("merchant_id", "BIGINT", skew("pme", 50000, 3)),
        ("appr_no", "VARCHAR(10)", "LPAD((n * 7919) % 100000000, 8, '0')"),
        ("amount", "DECIMAL(15,2)", money("pam", 30000, 4)),
        ("state", "VARCHAR(8)", pick("pst", ("OK", 940), ("CANCEL", 35), ("PARTIAL", 5), ("DECL", 20))),
        ("approved_at", "DATETIME(3)", ms(3_000_000)),
        ("canceled_at", "DATETIME NULL", nullable("pcx", 40, at(3_000_000, "2024-01-02"))),
        ("installment", "INT", pick("pin", (0, 850), (3, 90), (6, 40), (12, 20))),
    ], ["KEY idx_appr_card (card_id, approved_at)", "KEY idx_appr_merchant (merchant_id, approved_at)", "KEY idx_appr_at (approved_at)", "KEY idx_appr_no (appr_no)"])
    + table("settle", 2_000_000, [
        ("merchant_id", "BIGINT", skew("sme", 50000, 3)),
        ("appr_id", "BIGINT", "1 + (n - 1) * 3 DIV 2"),
        ("settle_date", "DATE", day(2_000_000)),
        ("gross", "DECIMAL(15,2)", money("sgr", 30000, 4)),
        ("fee", "DECIMAL(15,2) NULL", nullable("sfe", 990, f"{uni('sfv', 90000)} / 100")),
        ("paid_at", "DATETIME NULL", nullable("spd", 975, at(2_000_000, "2024-01-04"))),
    ], ["KEY idx_settle_date (settle_date)", "KEY idx_settle_merchant (merchant_id, settle_date)", "KEY idx_settle_appr (appr_id)"])
)

FDS = (
    table("login_ev", 3_000_000, [
        ("cust_id", "BIGINT", skew("lcu", 300000, 2)),
        ("ip", "VARCHAR(20)", f"CONCAT('10.', {rnd('li1', 40)}, '.', {rnd('li2', 250)}, '.', {rnd('li3', 250)})"),
        ("device_id", "VARCHAR(32)", f"MD5(CONCAT('dev', {uni('ldv', 400000)}))"),
        ("success", "INT", f"IF({rnd('lok', 100)} < 4, 0, 1)"),
        ("country", "CHAR(2)", pick("lco", ("KR", 980), ("US", 12), ("CN", 6), ("RU", 2))),
        ("logged_at", "DATETIME(3)", ms(3_000_000)),
    ], ["KEY idx_login_cust (cust_id, logged_at)", "KEY idx_login_at (logged_at)", "KEY idx_login_ip (ip)"])
    + table("alert", 600_000, [
        ("cust_id", "BIGINT", skew("acu", 300000, 2)),
        ("rule_code", "VARCHAR(8)", f"CONCAT('F', LPAD({skew('arc', 60, 2)}, 3, '0'))"),
        ("score", "DECIMAL(5,2)", f"{rnd('asc', 10000)} / 100"),
        ("state", "VARCHAR(8)", pick("ast", ("CLOSED", 940), ("OPEN", 40), ("REVIEW", 20))),
        ("created_at", "DATETIME(3)", ms(600_000)),
        ("closed_at", "DATETIME NULL", nullable("acl", 940, at(600_000, "2024-01-03"))),
    ], ["KEY idx_alert_cust (cust_id)", "KEY idx_alert_created (created_at)", "KEY idx_alert_state (state, created_at)"])
    + table("blacklist", 20_000, [
        ("ip", "VARCHAR(20) NULL", nullable("bip", 500, f"CONCAT('10.', {rnd('bi1', 40)}, '.', {rnd('bi2', 250)}, '.', {rnd('bi3', 250)})")),
        ("acct_no", "VARCHAR(20) NULL", nullable("bac", 600, f"CONCAT('100', LPAD({uni('bav', 500000)} * 7, 11, '0'))")),
        ("added_at", "DATETIME", at(20_000)),
    ], ["KEY idx_blacklist_ip (ip)", "KEY idx_blacklist_acct (acct_no)"])
    + table("xfer", 2_500_000, [
        ("from_acct", "BIGINT", skew("xfa", 500000, 2)),
        ("to_bank", "CHAR(3)", f"LPAD({uni('xtb', 20)}, 3, '0')"),
        ("to_acct", "VARCHAR(20)", f"CONCAT('100', LPAD({skew('xto', 500000, 2)} * 7, 11, '0'))"),
        ("amount", "DECIMAL(18,2)", money("xam", 100000, 4)),
        ("state", "VARCHAR(8)", pick("xst", ("DONE", 965), ("FAIL", 25), ("HOLD", 3), ("WAIT", 7))),
        ("requested_at", "DATETIME(3)", ms(2_500_000)),
        ("done_at", "DATETIME NULL", nullable("xdn", 965, at(2_500_000, "2024-01-01"))),
    ], ["KEY idx_xfer_from (from_acct, requested_at)", "KEY idx_xfer_to (to_acct)", "KEY idx_xfer_requested (requested_at)"])
)

BROKER = (
    table("trade", 3_000_000, [
        ("acct_id", "BIGINT", skew("tac", 200000, 2)),
        ("symbol", "VARCHAR(8)", f"CONCAT('S', LPAD({skew('tsy', 2500, 2)}, 5, '0'))"),
        ("side", "CHAR(1)", pick("tsd", ("B", 510), ("S", 490))),
        ("qty", "INT", skew("tqt", 1000, 3)),
        ("price", "DECIMAL(12,4)", f"{uni('tpr', 2000000)} / 10000 * 500"),
        ("fee", "DECIMAL(12,2) NULL", nullable("tfe", 980, f"{uni('tfv', 100000)} / 100")),
        ("traded_at", "DATETIME(3)", ms(3_000_000)),
        ("settle_date", "DATE", f"DATE({at(3_000_000)} + INTERVAL 2 DAY)"),
    ], ["KEY idx_trade_acct (acct_id, traded_at)", "KEY idx_trade_symbol (symbol, traded_at)", "KEY idx_trade_at (traded_at)", "KEY idx_trade_settle (settle_date)"])
    + table("holding", 800_000, [
        ("acct_id", "BIGINT", "1 + (n - 1) DIV 4"),
        ("symbol", "VARCHAR(8)", "CONCAT('S', LPAD(1 + (n * 617) % 2500, 5, '0'))"),
        ("qty", "INT", rnd("hqt", 2000)),
        ("avg_price", "DECIMAL(14,4)", f"{uni('hap', 2000000)} / 10000 * 500"),
    ], ["KEY idx_holding_acct (acct_id)", "KEY idx_holding_symbol (symbol)"])
    + table("quote", 1_825_000, [
        ("symbol", "VARCHAR(8)", "CONCAT('S', LPAD(1 + (n - 1) % 2500, 5, '0'))"),
        ("quote_date", "DATE", "DATE('2024-01-01') + INTERVAL ((n - 1) DIV 2500) DAY"),
        ("close_price", "DECIMAL(12,4)", f"{uni('qcp', 2000000)} / 10000 * 500"),
    ], ["KEY idx_quote_symbol (symbol, quote_date)", "KEY idx_quote_date (quote_date)"])
    + table("orderbook", 1_500_000, [
        ("acct_id", "BIGINT", skew("oac", 200000, 2)),
        ("symbol", "VARCHAR(8)", f"CONCAT('S', LPAD({skew('osy', 2500, 2)}, 5, '0'))"),
        ("state", "VARCHAR(8)", pick("ost", ("FILLED", 850), ("CANCEL", 130), ("OPEN", 15), ("REJECT", 5))),
        ("limit_price", "DECIMAL(12,4) NULL", nullable("olp", 800, f"{uni('olv', 2000000)} / 10000 * 500")),
        ("ordered_at", "DATETIME(3)", ms(1_500_000)),
    ], ["KEY idx_orderbook_acct (acct_id, ordered_at)", "KEY idx_orderbook_at (ordered_at)"])
)

FIN = {"corebank": COREBANK, "cardpay": CARDPAY, "fds": FDS, "broker": BROKER}
