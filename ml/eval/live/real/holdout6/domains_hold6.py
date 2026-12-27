"""holdout6 도메인. 앞의 넷은 금융(가맹점 정산·할부 상환·자금/환율·보험금 청구), 뒤의 넷은 비금융이다. 6회차 측정에 쓴 뒤 개발용으로 넘겼다.

앞선 세트의 '주체-내역' 한 틀을 버리고 도메인마다 표 모양을 다르게 했다. 문자열 일자(YYYYMMDD)·시각(HHMMSS),
초 단위 정수 시각, Y/N 삭제 표시, 유효기간 이력, 문자열에 담은 숫자 코드를 섞었다.
"""
from domains_hold4_fin import day, money, ms
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def ymd(rows, start="2024-01-01", days=730):
    return f"DATE_FORMAT({at(rows, start, days)}, '%Y%m%d')"


def hms(salt):
    return f"DATE_FORMAT(SEC_TO_TIME({rnd(salt, 86400)}), '%H%i%s')"


def epoch(rows):
    return f"TIMESTAMPDIFF(SECOND, '1970-01-01', {at(rows)})"


def yn(salt, per1000):
    return f"IF({rnd(salt, 1000)} < {per1000}, 'Y', 'N')"


ACQUIRE = (
    table("merchant", 100_000, [
        ("mer_code", "VARCHAR(12)", "CAST(700000000 + n AS CHAR)"),
        ("biz_no", "VARCHAR(12)", "CONCAT(LPAD(n % 900 + 100, 3, '0'), '-', LPAD(n % 89 + 10, 2, '0'), '-', LPAD(n % 100000, 5, '0'))"),
        ("trade_name", "VARCHAR(60)", f"CONCAT({word('aqn')}, ' Store ', n)"),
        ("mcc", "CHAR(4)", pick("aqm", ("5411", 400), ("5812", 350), ("5999", 200), ("7995", 50))),
        ("use_yn", "CHAR(1)", yn("aqu", 950)),
        ("opened_ymd", "CHAR(8)", ymd(100_000, "2015-01-01", 3600)),
    ], ["UNIQUE KEY uk_merchant_code (mer_code)", "KEY idx_merchant_biz (biz_no)"])
    + table("sale_slip", 2_600_000, [
        ("merchant_id", "BIGINT", skew("aqs", 100000, 2)),
        ("sale_ymd", "CHAR(8)", ymd(2_600_000)),
        ("sale_hms", "CHAR(6)", hms("aqh")),
        ("approval_no", "VARCHAR(12)", "LPAD(n * 13 % 100000000, 8, '0')"),
        ("card_bin", "CHAR(6)", pick("aqb", ("411111", 400), ("540926", 350), ("356417", 200), ("625000", 50))),
        ("sale_amt", "DECIMAL(15,0)", f"{skew('aqa', 100000, 4)} * 100"),
        ("fee_amt", "DECIMAL(15,2) NULL", nullable("aqf", 850, money("aqfv", 3000))),
        ("kind_cd", "CHAR(2)", pick("aqk", ("10", 930), ("20", 55), ("30", 12), ("90", 3))),
        ("settle_ymd", "CHAR(8) NULL", nullable("aqt", 930, ymd(2_600_000, "2024-01-03", 730))),
        ("del_yn", "CHAR(1)", yn("aqd", 10)),
    ], ["KEY idx_slip_ymd (sale_ymd, merchant_id)", "KEY idx_slip_mer (merchant_id, sale_ymd)", "KEY idx_slip_appr (approval_no)"])
    + table("fee_rate", 300_000, [
        ("merchant_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("start_ymd", "CHAR(8)", "CONCAT(2023 + (n - 1) DIV 100000, '0101')"),
        ("rate", "DECIMAL(6,4)", f"({rnd('aqr', 300)} + 50) / 10000"),
    ], ["KEY idx_rate_mer (merchant_id, start_ymd)"])
)

INSTALLMENT = (
    table("contract", 200_000, [
        ("contract_no", "VARCHAR(16)", "CONCAT('LN', LPAD(n, 10, '0'))"),
        ("member_no", "VARCHAR(10)", "CAST(10000000 + n % 120000 AS CHAR)"),
        ("goods", "VARCHAR(10)", pick("ing", ("CAR", 500), ("DEVICE", 350), ("MEDICAL", 140), ("ETC", 10))),
        ("principal", "DECIMAL(15,0)", f"{skew('inp', 50000, 3)} * 1000"),
        ("months", "INT", f"12 * (1 + {rnd('inm', 5)})"),
        ("contracted_on", "DATE", day(200_000, "2020-01-01", 2190)),
        ("state_cd", "VARCHAR(2)", pick("ins", ("01", 800), ("02", 170), ("03", 25), ("09", 5))),
    ], ["UNIQUE KEY uk_contract_no (contract_no)", "KEY idx_contract_member (member_no)", "KEY idx_contract_on (contracted_on)"])
    + table("schedule", 2_400_000, [
        ("contract_id", "BIGINT", "1 + (n - 1) % 200000"),
        ("seq_no", "INT", "1 + (n - 1) DIV 200000"),
        ("due_on", "DATE", "DATE('2025-01-05') + INTERVAL ((n - 1) DIV 200000) MONTH + INTERVAL (n % 20) DAY"),
        ("due_amt", "DECIMAL(15,0)", money("ind", 5000)),
        ("paid_amt", "DECIMAL(15,0) NULL", nullable("inq", 880, money("ind", 5000))),
        ("paid_at", "DATETIME NULL", nullable("inq", 880, at(2_400_000, "2025-01-01", 364))),
        ("late_fee", "DECIMAL(15,0) NULL", nullable("inl", 40, money("inlv", 500))),
    ], ["KEY idx_schedule_contract (contract_id, seq_no)", "KEY idx_schedule_due (due_on)"])
)

TREASURY = (
    table("book", 2_000, [
        ("book_cd", "VARCHAR(8)", "CONCAT('BK', LPAD(n, 5, '0'))"),
        ("desk", "VARCHAR(8)", pick("trd", ("FX", 500), ("BOND", 300), ("EQUITY", 180), ("ALM", 20))),
    ], ["UNIQUE KEY uk_book_cd (book_cd)"])
    + table("fx_rate", 1_500_000, [
        ("ccy", "CHAR(3)", "ELT(1 + n % 8, 'USD', 'JPY', 'EUR', 'CNY', 'GBP', 'CHF', 'AUD', 'VND')"),
        ("quoted_at", "DATETIME", at(1_500_000)),
        ("mid", "DECIMAL(12,4)", f"({rnd('trm', 2000000)} + 1000000) / 1000"),
        ("source_cd", "VARCHAR(8)", pick("trs", ("REUTERS", 600), ("BLOOM", 390), ("MANUAL", 10))),
    ], ["KEY idx_rate_ccy (ccy, quoted_at)", "KEY idx_rate_at (quoted_at)"])
    + table("deal", 1_800_000, [
        ("book_id", "BIGINT", skew("trb", 2000, 2)),
        ("deal_ref", "VARCHAR(20)", "CONCAT('FX-', LPAD(n, 10, '0'))"),
        ("ccy", "CHAR(3)", pick("trc", ("USD", 700), ("JPY", 150), ("EUR", 120), ("CNY", 28), ("VND", 2))),
        ("side", "CHAR(1)", pick("tri", ("B", 510), ("S", 490))),
        ("notional", "DECIMAL(18,2)", money("trn", 100000, 4)),
        ("traded_at", "DATETIME(3)", ms(1_800_000)),
        ("value_on", "DATE", day(1_800_000, "2024-01-03", 730)),
        ("cancel_at", "DATETIME NULL", nullable("trx", 15, at(1_800_000))),
        ("trader", "VARCHAR(12)", f"CONCAT('T', LPAD({skew('trt', 400)}, 4, '0'))"),
    ], ["KEY idx_deal_book (book_id, traded_at)", "KEY idx_deal_traded (traded_at)", "KEY idx_deal_value (value_on)", "UNIQUE KEY uk_deal_ref (deal_ref)"])
)

CLAIMS = (
    table("policy", 400_000, [
        ("policy_no", "VARCHAR(16)", "CONCAT('P', LPAD(n, 11, '0'))"),
        ("holder_name", "VARCHAR(40)", f"CONCAT({word('clh')}, '-', n % 90000)"),
        ("mobile", "VARCHAR(16)", "CONCAT('010-', LPAD(n * 37 % 10000, 4, '0'), '-', LPAD(n % 10000, 4, '0'))"),
        ("product_cd", "VARCHAR(6)", pick("clp", ("HLTH", 500), ("AUTO", 300), ("LIFE", 190), ("PET", 10))),
        ("begin_on", "DATE", day(400_000, "2018-01-01", 2900)),
        ("end_on", "DATE NULL", nullable("cle", 120, day(400_000, "2024-01-01", 700))),
    ], ["UNIQUE KEY uk_policy_no (policy_no)", "KEY idx_policy_holder (holder_name)", "KEY idx_policy_mobile (mobile)"])
    + table("claim", 1_600_000, [
        ("policy_id", "BIGINT", skew("clc", 400000, 2)),
        ("accident_on", "DATE", day(1_600_000, "2023-12-01", 730)),
        ("received_ts", "BIGINT", epoch(1_600_000)),
        ("claim_amt", "DECIMAL(15,0)", money("cla", 100000, 4)),
        ("paid_amt", "DECIMAL(15,0) NULL", nullable("clq", 820, money("clqv", 90000, 4))),
        ("step", "VARCHAR(10)", pick("cls", ("CLOSED", 930), ("REVIEW", 45), ("SURVEY", 20), ("FRAUD", 5))),
        ("adjuster", "VARCHAR(10) NULL", nullable("clj", 900, f"CONCAT('A', LPAD({uni('cljv', 800)}, 4, '0'))")),
        ("diag_code", "VARCHAR(8)", f"CONCAT(ELT({uni('cld', 5)}, 'S', 'M', 'J', 'K', 'C'), LPAD({rnd('cldn', 100)}, 2, '0'))"),
    ], ["KEY idx_claim_policy (policy_id)", "KEY idx_claim_received (received_ts)", "KEY idx_claim_accident (accident_on)"])
)

MESSENGER = (
    table("room", 150_000, [
        ("title", "VARCHAR(60)", f"CONCAT({word('mst')}, ' room ', n)"),
        ("room_kind", "VARCHAR(8)", pick("msk", ("DIRECT", 700), ("GROUP", 295), ("NOTICE", 5))),
        ("made_at", "DATETIME", at(150_000)),
    ])
    + table("joined", 1_200_000, [
        ("room_id", "BIGINT", "1 + (n - 1) % 150000"),
        ("account_id", "BIGINT", skew("msj", 300000, 2)),
        ("last_read_id", "BIGINT", uni("msr", 2500000)),
        ("left_at", "DATETIME NULL", nullable("msl", 80, at(1_200_000))),
    ], ["KEY idx_joined_room (room_id, account_id)", "KEY idx_joined_account (account_id)"])
    + table("message", 2_500_000, [
        ("room_id", "BIGINT", skew("msm", 150000, 3)),
        ("sender_id", "BIGINT", skew("mss", 300000, 2)),
        ("body", "VARCHAR(120)", f"CONCAT({word('msb1')}, ' ', {word('msb2')}, ' ', n)"),
        ("content_kind", "VARCHAR(8)", pick("msc", ("TEXT", 900), ("IMAGE", 80), ("FILE", 18), ("POLL", 2))),
        ("sent_at", "DATETIME(3)", ms(2_500_000)),
        ("hidden", "TINYINT", f"IF({rnd('msh', 1000)} < 12, 1, 0)"),
        ("reply_to", "BIGINT NULL", nullable("msp", 30, uni("mspv", 2500000))),
    ], ["KEY idx_message_room (room_id, id)", "KEY idx_message_sent (sent_at)"])
)

CIVIL = (
    table("office", 3_000, [
        ("region", "VARCHAR(10)", pick("cvr", ("SEOUL", 400), ("BUSAN", 250), ("DAEGU", 200), ("JEJU", 150))),
        ("office_name", "VARCHAR(40)", "CONCAT('office-', n)"),
    ])
    + table("petition", 2_000_000, [
        ("office_id", "BIGINT", skew("cvo", 3000, 2)),
        ("petition_no", "VARCHAR(20)", "CONCAT(DATE_FORMAT(" + at(2_000_000) + ", '%Y'), '-', LPAD(n, 9, '0'))"),
        ("subject", "VARCHAR(80)", f"CONCAT({word('cvs1')}, ' ', {word('cvs2')}, ' request ', n % 5000)"),
        ("field_cd", "CHAR(3)", pick("cvf", ("TRF", 450), ("ENV", 300), ("TAX", 240), ("SAF", 10))),
        ("filed_ymd", "VARCHAR(10)", "DATE_FORMAT(" + at(2_000_000) + ", '%Y-%m-%d')"),
        ("answered_at", "DATETIME NULL", nullable("cva", 920, at(2_000_000, "2024-01-08", 730))),
        ("priority", "INT", f"1 + FLOOR(POW({rnd('cvp', 1000)} / 1000, 4) * 5)"),
        ("public_yn", "CHAR(1)", yn("cvu", 600)),
    ], ["KEY idx_petition_office (office_id, filed_ymd)", "KEY idx_petition_filed (filed_ymd)", "KEY idx_petition_no (petition_no)"])
)

RECRUIT = (
    table("posting", 60_000, [
        ("company_id", "BIGINT", skew("rcc", 5000)),
        ("title", "VARCHAR(80)", f"CONCAT({word('rct')}, ' engineer ', n)"),
        ("opens_at", "DATETIME", at(60_000)),
        ("closes_at", "DATETIME", at(60_000, "2024-02-01", 730)),
        ("salary_min", "INT NULL", nullable("rcs", 700, f"(3000 + {rnd('rcsv', 70)} * 100)")),
    ], ["KEY idx_posting_company (company_id)", "KEY idx_posting_opens (opens_at)"])
    + table("applicant", 500_000, [
        ("email", "VARCHAR(60)", "CONCAT(IF(n % 7 = 0, 'User', 'user'), n, '@mail', n % 20, '.test')"),
        ("phone", "VARCHAR(16)", "CONCAT('010', LPAD(n * 91 % 100000000, 8, '0'))"),
        ("career_years", "INT", f"{skew('rcy', 20, 2)}"),
    ], ["UNIQUE KEY uk_applicant_email (email)", "KEY idx_applicant_phone (phone)"])
    + table("application", 2_200_000, [
        ("posting_id", "BIGINT", skew("rcp", 60000, 2)),
        ("applicant_id", "BIGINT", uni("rca", 500000)),
        ("stage", "VARCHAR(10)", pick("rcg", ("APPLIED", 800), ("SCREEN", 150), ("INTERVIEW", 45), ("OFFER", 5))),
        ("applied_at", "DATETIME", at(2_200_000)),
        ("updated_at", "DATETIME", at(2_200_000, "2024-01-05", 730)),
        ("score", "DECIMAL(5,1) NULL", nullable("rco", 250, f"{rnd('rcov', 1000)} / 10")),
    ], ["KEY idx_application_posting (posting_id)", "KEY idx_application_applicant (applicant_id)", "KEY idx_application_applied (applied_at)"])
)

RENTAL = (
    table("station", 5_000, [
        ("district", "VARCHAR(10)", pick("rtd", ("NORTH", 400), ("SOUTH", 350), ("EAST", 230), ("ISLE", 20))),
        ("label", "VARCHAR(40)", "CONCAT('station-', n)"),
    ])
    + table("bike", 80_000, [
        ("serial_no", "VARCHAR(12)", "CONCAT('BK-', LPAD(n, 7, '0'))"),
        ("station_id", "BIGINT", uni("rtb", 5000)),
        ("battery", "INT", rnd("rte", 101)),
        ("retired", "TINYINT", f"IF({rnd('rtr', 1000)} < 30, 1, 0)"),
    ], ["UNIQUE KEY uk_bike_serial (serial_no)", "KEY idx_bike_station (station_id)"])
    + table("ride_log", 2_800_000, [
        ("bike_id", "BIGINT", uni("rtl", 80000)),
        ("rider_id", "BIGINT", skew("rtu", 400000, 2)),
        ("from_station", "BIGINT", skew("rtf", 5000, 2)),
        ("to_station", "BIGINT NULL", nullable("rtt", 995, uni("rttv", 5000))),
        ("start_ts", "BIGINT", epoch(2_800_000)),
        ("ride_sec", "INT", f"60 + {skew('rts', 7200, 3)}"),
        ("fare", "INT", f"1000 + {skew('rta', 300, 4)} * 100"),
        ("pay_cd", "VARCHAR(8)", pick("rtp", ("CARD", 700), ("PASS", 270), ("POINT", 28), ("FREE", 2))),
    ], ["KEY idx_ride_bike (bike_id, start_ts)", "KEY idx_ride_rider (rider_id)", "KEY idx_ride_start (start_ts)"])
)

HOLDOUT6 = {"acquire": ACQUIRE, "installment": INSTALLMENT, "treasury": TREASURY, "claims": CLAIMS,
            "messenger": MESSENGER, "civil": CIVIL, "recruit": RECRUIT, "rental": RENTAL}
