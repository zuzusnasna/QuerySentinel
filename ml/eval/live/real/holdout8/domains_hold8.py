"""holdout8 도메인. 앞의 넷은 금융(총계정원장·펀드·지방세·리스), 뒤의 넷은 비금융(약국·고객센터·영상 시청·전기차 충전)이다.
8회차 측정에 쓴 뒤 개발용으로 넘겼다.

앞선 세트와 다른 작성 습관을 섞었다. 회계연도/월 분리 컬럼, 차변·대변 행, 유효기간 이력(9999-12-31), 소프트 삭제,
epoch 초·밀리초, 해시 문자열 식별자, 쉼표로 감싼 태그 목록, 'YYYY-MM' 문자열.
"""
from domains_hold4_fin import day, money
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def epoch(expr):
    """+09:00 벽시계 시각의 epoch 초. 세션 시간대와 무관하게 같은 값이 나온다."""
    return f"(TIMESTAMPDIFF(SECOND, '1970-01-01 00:00:00', {expr}) - 32400)"


LEDGER = (
    table("gl_account", 20_000, [
        ("code", "VARCHAR(10)", "CONCAT(1 + n % 5, LPAD(n, 6, '0'))"),
        ("title", "VARCHAR(40)", f"CONCAT({word('gat')}, ' account ', n)"),
        ("kind", "CHAR(1)", "ELT(1 + n % 5, 'A', 'L', 'E', 'R', 'X')"),
        ("closed", "CHAR(1)", pick("gac", ("N", 950), ("Y", 50))),
    ], ["UNIQUE KEY uk_gl_code (code)"])
    + table("journal", 600_000, [
        ("slip_no", "VARCHAR(16)", "CONCAT('JV', DATE_FORMAT(" + at(600_000) + ", '%y%m'), '-', LPAD(n, 8, '0'))"),
        ("fy", "SMALLINT", "YEAR(" + at(600_000) + ")"),
        ("period", "TINYINT", "MONTH(" + at(600_000) + ")"),
        ("posted_on", "DATE", day(600_000)),
        ("dept_no", "INT", uni("jdp", 500)),
        ("approved_at", "DATETIME NULL", nullable("jap", 970, at(600_000))),
        ("reversed_of", "BIGINT NULL", nullable("jrv", 8, uni("jrvv", 600_000))),
    ], ["UNIQUE KEY uk_slip_no (slip_no)", "KEY idx_journal_fy (fy, period)", "KEY idx_journal_posted (posted_on)", "KEY idx_journal_dept (dept_no)"])
    + table("journal_line", 2_400_000, [
        ("journal_id", "BIGINT", "1 + (n - 1) % 600000"),
        ("line_no", "INT", "1 + (n - 1) DIV 600000"),
        ("account_id", "BIGINT", skew("jla", 20000, 2)),
        ("dr", "DECIMAL(15,0)", f"IF((n - 1) DIV 600000 < 2, {money('jld', 90000, 3)}, 0)"),
        ("cr", "DECIMAL(15,0)", f"IF((n - 1) DIV 600000 < 2, 0, {money('jlc', 90000, 3)})"),
        ("cost_center", "VARCHAR(6) NULL", nullable("jlcc", 600, f"CONCAT('CC', LPAD({uni('jlccv', 300)}, 4, '0'))")),
    ], ["KEY idx_line_journal (journal_id, line_no)", "KEY idx_line_account (account_id)", "KEY idx_line_cc (cost_center)"])
)

FUND = (
    table("fund", 3_000, [
        ("fund_cd", "CHAR(6)", "LPAD(n * 37 % 1000000, 6, '0')"),
        ("fund_name", "VARCHAR(60)", f"CONCAT({word('fdn')}, ' fund ', n)"),
        ("risk", "TINYINT", "1 + n % 6"),
        ("launched_on", "DATE", day(3_000, "2010-01-01", 5000)),
    ], ["UNIQUE KEY uk_fund_cd (fund_cd)"])
    + table("nav", 2_190_000, [
        ("fund_id", "BIGINT", "1 + (n - 1) % 3000"),
        ("base_on", "DATE", "DATE('2024-01-01') + INTERVAL ((n - 1) DIV 3000) DAY"),
        ("price", "DECIMAL(12,2)", f"900 + {rnd('nvp', 40000)} / 100"),
        ("aum", "DECIMAL(18,0)", money("nva", 1000000, 3)),
    ], ["UNIQUE KEY uk_nav (fund_id, base_on)", "KEY idx_nav_on (base_on)"])
    + table("fund_order", 2_200_000, [
        ("fund_id", "BIGINT", skew("foa", 3000, 2)),
        ("cust_no", "CHAR(10)", f"LPAD({uni('foc', 300000)}, 10, '0')"),
        ("kind", "CHAR(1)", pick("fok", ("S", 700), ("R", 300))),
        ("amt", "DECIMAL(15,0)", money("fom", 100000, 4)),
        ("requested_at", "BIGINT", epoch(at(2_200_000))),
        ("settled_on", "DATE NULL", nullable("fos", 960, day(2_200_000, "2024-01-03", 730))),
        ("state_cd", "TINYINT", pick("foz", ("20", 955), ("10", 35), ("80", 7), ("90", 3))),
    ], ["KEY idx_fo_fund (fund_id, requested_at)", "KEY idx_fo_cust (cust_no)", "KEY idx_fo_req (requested_at)", "KEY idx_fo_settled (settled_on)"])
)

LEVY = (
    table("taxpayer", 300_000, [
        ("tax_key", "CHAR(16)", "LEFT(MD5(CONCAT('tk', n)), 16)"),
        ("payer_name", "VARCHAR(40)", f"CONCAT({word('tpn')}, ' ', n % 60000)"),
        ("region_cd", "CHAR(5)", f"CONCAT(ELT({uni('tpr', 5)}, '11', '26', '27', '41', '50'), LPAD({uni('tprv', 30)}, 3, '0'))"),
        ("kind", "CHAR(1)", pick("tpk", ("P", 850), ("C", 140), ("F", 10))),
    ], ["UNIQUE KEY uk_tax_key (tax_key)", "KEY idx_payer_name (payer_name)", "KEY idx_payer_region (region_cd)"])
    + table("levy", 2_200_000, [
        ("taxpayer_id", "BIGINT", uni("lvt", 300000)),
        ("tax_item", "CHAR(4)", pick("lvi", ("1001", 400), ("1002", 350), ("2001", 200), ("3001", 45), ("9001", 5))),
        ("tax_year", "SMALLINT", "YEAR(" + at(2_200_000) + ")"),
        ("tax_term", "TINYINT", "IF(MONTH(" + at(2_200_000) + ") <= 6, 1, 2)"),
        ("levied_at", "DATETIME", at(2_200_000)),
        ("due_on", "DATE", "DATE(" + at(2_200_000) + ") + INTERVAL 30 DAY"),
        ("amount", "DECIMAL(15,0)", money("lva", 100000, 4)),
        ("status", "VARCHAR(8)", pick("lvs", ("PAID", 900), ("OPEN", 75), ("OVERDUE", 22), ("WRITEOFF", 3))),
        ("epay_no", "VARCHAR(19)", "CONCAT(DATE_FORMAT(" + at(2_200_000) + ", '%Y'), '-', LPAD(n, 12, '0'))"),
        ("deleted_at", "DATETIME NULL", nullable("lvd", 15, at(2_200_000))),
    ], ["UNIQUE KEY uk_epay_no (epay_no)", "KEY idx_levy_payer (taxpayer_id, tax_year)", "KEY idx_levy_levied (levied_at)", "KEY idx_levy_due (due_on)"])
    + table("receipt", 1_800_000, [
        ("levy_id", "BIGINT", uni("rcl", 2200000)),
        ("received_at", "DATETIME", at(1_800_000)),
        ("amount", "DECIMAL(15,0)", money("rca", 100000, 4)),
        ("method", "CHAR(2)", pick("rcm", ("BK", 500), ("CD", 350), ("VA", 140), ("CS", 10))),
        ("cancel_yn", "CHAR(1)", pick("rcc", ("N", 988), ("Y", 12))),
    ], ["KEY idx_receipt_levy (levy_id)", "KEY idx_receipt_at (received_at)"])
)

LEASING = (
    table("lessee", 100_000, [
        ("biz_no", "VARCHAR(14)", "CONCAT(LPAD(n % 1000, 3, '0'), '-', LPAD(n % 100, 2, '0'), '-', LPAD(n, 6, '0'))"),
        ("corp_name", "VARCHAR(60)", f"CONCAT({word('lsn')}, ' motors ', n)"),
        ("grade", "CHAR(2)", pick("lsg", ("A1", 300), ("B1", 450), ("C1", 240), ("D1", 10))),
    ], ["UNIQUE KEY uk_biz_no (biz_no)", "KEY idx_lessee_name (corp_name)"])
    + table("lease", 300_000, [
        ("lease_no", "VARCHAR(14)", "CONCAT('LS', LPAD(n, 10, '0'))"),
        ("lessee_id", "BIGINT", skew("lsl", 100000, 2)),
        ("plate", "VARCHAR(12)", "CONCAT(LPAD(n % 90 + 10, 2, '0'), ELT(1 + n % 4, 'GA', 'NA', 'DA', 'HO'), LPAD(n * 7 % 10000, 4, '0'))"),
        ("start_on", "DATE", day(300_000, "2022-01-01", 1400)),
        ("end_on", "DATE", "DATE(" + at(300_000, "2022-01-01", 1400) + ") + INTERVAL (12 + 12 * (n % 4)) MONTH"),
        ("monthly", "DECIMAL(12,0)", money("lsm", 3000, 2)),
        ("state", "CHAR(1)", pick("lss", ("A", 700), ("E", 270), ("T", 25), ("X", 5))),
    ], ["UNIQUE KEY uk_lease_no (lease_no)", "KEY idx_lease_lessee (lessee_id)", "KEY idx_lease_plate (plate)", "KEY idx_lease_start (start_on)", "KEY idx_lease_end (end_on)"])
    + table("billing", 2_400_000, [
        ("lease_id", "BIGINT", "1 + (n - 1) % 300000"),
        ("seq", "INT", "1 + (n - 1) DIV 300000"),
        ("bill_on", "DATE", "DATE('2025-01-05') + INTERVAL ((n - 1) DIV 300000) MONTH + INTERVAL (n % 20) DAY"),
        ("amt", "DECIMAL(12,0)", money("bla", 3000, 2)),
        ("paid_amt", "DECIMAL(12,0) NULL", nullable("blp", 930, money("blpv", 3000, 2))),
        ("paid_on", "DATE NULL", nullable("blp", 930, "DATE('2025-01-07') + INTERVAL ((n - 1) DIV 300000) MONTH + INTERVAL (n % 25) DAY")),
    ], ["UNIQUE KEY uk_billing (lease_id, seq)", "KEY idx_billing_on (bill_on)", "KEY idx_billing_paid (paid_on)"])
    + table("rate_hist", 900_000, [
        ("lease_id", "BIGINT", "1 + (n - 1) % 300000"),
        ("valid_from", "DATE", "DATE('2024-01-01') + INTERVAL ((n - 1) DIV 300000) * 8 MONTH"),
        ("valid_to", "DATE", "IF((n - 1) DIV 300000 = 2, DATE('9999-12-31'), DATE('2024-01-01') + INTERVAL ((n - 1) DIV 300000 + 1) * 8 MONTH - INTERVAL 1 DAY)"),
        ("rate", "DECIMAL(5,2)", f"({rnd('rhr', 900)} + 300) / 100"),
    ], ["KEY idx_rate_lease (lease_id, valid_from)"])
)

PHARMACY = (
    table("drug", 30_000, [
        ("drug_cd", "VARCHAR(9)", "LPAD(n * 101 % 1000000000, 9, '0')"),
        ("drug_name", "VARCHAR(60)", f"CONCAT({word('drn')}, ' tab ', n)"),
        ("narcotic", "TINYINT", "IF(n % 200 = 0, 1, 0)"),
    ], ["UNIQUE KEY uk_drug_cd (drug_cd)", "KEY idx_drug_name (drug_name)"])
    + table("rx", 1_500_000, [
        ("hospital_cd", "CHAR(8)", f"CONCAT('H', LPAD({skew('rxh', 4000, 2)}, 7, '0'))"),
        ("patient_key", "VARCHAR(12)", f"LEFT(MD5(CONCAT('pt', {uni('rxp', 250000)})), 12)"),
        ("issued_at", "DATETIME", at(1_500_000)),
        ("dispensed_at", "DATETIME NULL", nullable("rxd", 940, at(1_500_000) + f" + INTERVAL {rnd('rxw', 7200)} SECOND")),
        ("store_id", "INT", uni("rxs", 3000)),
    ], ["KEY idx_rx_patient (patient_key, issued_at)", "KEY idx_rx_issued (issued_at)", "KEY idx_rx_hospital (hospital_cd)", "KEY idx_rx_store (store_id, issued_at)"])
    + table("rx_item", 2_800_000, [
        ("rx_id", "BIGINT", "1 + (n - 1) % 1500000"),
        ("drug_id", "BIGINT", skew("rid", 30000, 3)),
        ("dose", "DECIMAL(6,2)", f"(1 + {rnd('ris', 16)}) / 4"),
        ("days", "INT", pick("riy", ("3", 500), ("7", 300), ("30", 180), ("90", 20))),
    ], ["KEY idx_item_rx (rx_id)", "KEY idx_item_drug (drug_id)"])
    + table("stock", 900_000, [
        ("store_id", "INT", "1 + (n - 1) % 3000"),
        ("drug_id", "BIGINT", uni("skd", 30000)),
        ("expire_ym", "CHAR(7)", "DATE_FORMAT(DATE('2025-10-01') + INTERVAL " + rnd("ske", 40) + " MONTH, '%Y-%m')"),
        ("qty", "INT", skew("skq", 2000, 3)),
    ], ["KEY idx_stock_store (store_id, drug_id)", "KEY idx_stock_expire (expire_ym)"])
)

HELPDESK = (
    table("agent", 2_000, [
        ("login", "VARCHAR(20)", "CONCAT('agent', n)"),
        ("team", "VARCHAR(10)", pick("agt", ("CARE", 500), ("TECH", 350), ("BILLING", 150))),
    ], ["UNIQUE KEY uk_agent_login (login)"])
    + table("case_ticket", 1_800_000, [
        ("ticket_key", "VARCHAR(12)", "CONCAT('HD-', LPAD(n, 8, '0'))"),
        ("requester", "VARCHAR(60)", f"CONCAT('u', {uni('tkr', 200000)}, '@mail.test')"),
        ("agent_id", "BIGINT NULL", nullable("tka", 960, uni("tkav", 2000))),
        ("priority", "TINYINT", pick("tkp", ("3", 600), ("2", 300), ("1", 95), ("0", 5))),
        ("status", "VARCHAR(10)", pick("tks", ("CLOSED", 920), ("OPEN", 45), ("PENDING", 30), ("SPAM", 5))),
        ("tags", "VARCHAR(60)", f"CONCAT(',', ELT({uni('tkg', 4)}, 'billing', 'bug', 'howto', 'account'), ',', IF(n % 250 = 0, 'vip,', ''))"),
        ("subject", "VARCHAR(80)", f"CONCAT({word('tks1')}, ' ', {word('tks2')}, ' issue ', n % 5000)"),
        ("created_at", "DATETIME", at(1_800_000)),
        ("resolved_at", "DATETIME NULL", nullable("tkv", 920, at(1_800_000) + f" + INTERVAL {skew('tkvd', 70_000_000, 6)} SECOND")),
    ], ["UNIQUE KEY uk_ticket_key (ticket_key)", "KEY idx_case_requester (requester)", "KEY idx_case_agent (agent_id, created_at)", "KEY idx_case_created (created_at)", "KEY idx_case_resolved (resolved_at)"])
    + table("reply", 2_800_000, [
        ("ticket_id", "BIGINT", "1 + (n - 1) % 1800000"),
        ("author_kind", "CHAR(1)", pick("rpa", ("C", 550), ("A", 430), ("S", 20))),
        ("sent_at", "DATETIME", at(2_800_000)),
        ("chars", "INT", skew("rpc", 4000, 3)),
    ], ["KEY idx_reply_ticket (ticket_id, sent_at)", "KEY idx_reply_sent (sent_at)"])
)

VOD = (
    table("viewer", 500_000, [
        ("uid", "VARCHAR(32)", "MD5(CONCAT('vw', n))"),
        ("country", "CHAR(2)", pick("vwc", ("KR", 600), ("JP", 200), ("US", 190), ("MN", 10))),
        ("plan", "VARCHAR(8)", pick("vwp", ("BASIC", 550), ("STD", 300), ("PREMIUM", 150))),
        ("signed_on", "DATE", day(500_000, "2019-01-01", 2500)),
    ], ["UNIQUE KEY uk_viewer_uid (uid)"])
    + table("video", 40_000, [
        ("video_cd", "VARCHAR(10)", "CONCAT('V', LPAD(n, 7, '0'))"),
        ("video_name", "VARCHAR(60)", f"CONCAT({word('vdn')}, ' story ', n)"),
        ("released", "SMALLINT", f"1980 + {rnd('vdy', 46)}"),
        ("age_rating", "VARCHAR(4)", pick("vdr", ("ALL", 400), ("12", 300), ("15", 220), ("19", 80))),
    ], ["UNIQUE KEY uk_video_cd (video_cd)"])
    + table("play", 2_800_000, [
        ("viewer_id", "BIGINT", skew("plv", 500000, 2)),
        ("video_id", "BIGINT", skew("pld", 40000, 3)),
        ("started_at", "DATETIME", at(2_800_000)),
        ("seconds", "INT", skew("pls2", 7200, 2)),
        ("device", "VARCHAR(8)", pick("plx", ("MOBILE", 550), ("TV", 300), ("WEB", 148), ("VR", 2))),
        ("completed", "TINYINT", pick("plz", ("0", 600), ("1", 400))),
    ], ["KEY idx_play_viewer (viewer_id, started_at)", "KEY idx_play_video (video_id, started_at)", "KEY idx_play_started (started_at)"])
)

EVCHARGE = (
    table("site", 30_000, [
        ("site_cd", "VARCHAR(8)", "CONCAT('ST', LPAD(n, 5, '0'))"),
        ("sido", "VARCHAR(10)", pick("sts", ("SEOUL", 300), ("GYEONGGI", 400), ("BUSAN", 280), ("JEJU", 20))),
    ], ["UNIQUE KEY uk_site_cd (site_cd)"])
    + table("charger", 120_000, [
        ("site_id", "BIGINT", uni("chs", 30000)),
        ("kind", "CHAR(2)", pick("chk", ("AC", 800), ("DC", 200))),
        ("kw", "INT", pick("chw", ("7", 700), ("50", 180), ("100", 100), ("350", 20))),
    ], ["KEY idx_charger_site (site_id)"])
    + table("charge_log", 2_600_000, [
        ("charger_id", "BIGINT", skew("clc", 120000, 2)),
        ("card_no", "CHAR(16)", f"LPAD({uni('cld', 200000)} * 4999, 16, '0')"),
        ("began_ms", "BIGINT", epoch(at(2_600_000)) + " * 1000 + n % 1000"),
        ("ended_at", "DATETIME NULL", nullable("cle", 990, at(2_600_000, "2024-01-02", 730))),
        ("kwh", "DECIMAL(7,3)", f"{rnd('clk', 80000)} / 1000"),
        ("fee", "INT", skew("clf", 60000, 2)),
        ("result_cd", "CHAR(2)", pick("clr", ("00", 955), ("11", 30), ("42", 13), ("99", 2))),
    ], ["KEY idx_log_charger (charger_id, began_ms)", "KEY idx_log_card (card_no)", "KEY idx_log_began (began_ms)", "KEY idx_log_ended (ended_at)"])
)

HOLDOUT8 = {"ledger": LEDGER, "fund": FUND, "levy": LEVY, "leasing": LEASING,
            "pharmacy": PHARMACY, "helpdesk": HELPDESK, "vod": VOD, "evcharge": EVCHARGE}
