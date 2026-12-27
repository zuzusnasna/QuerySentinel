"""두 번째 봉인 세트의 도메인: hotel(숙박), lms(온라인 강의), bank(계좌·카드), wms(물류창고). 규칙을 고치는 쪽은 열지 않는다."""
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def day(rows, start="2024-01-01", days=730):
    return f"DATE({at(rows, start, days)})"


def plus(expr, salt, top, unit="DAY"):
    return f"{expr} + INTERVAL {rnd(salt, top)} {unit}"


HOTEL = (
    table("hotels", 3000, [
        ("city", "VARCHAR(20)", f"CONCAT('city-', {uni('hc', 80)})"),
        ("name", "VARCHAR(60)", f"CONCAT({word('hn')}, ' hotel ', n)"),
        ("stars", "INT", uni("hs", 5)),
    ])
    + table("guests", 300_000, [
        ("email", "VARCHAR(80)", "CONCAT('guest',n,'@stay.example')"),
        ("mobile", "VARCHAR(20)", "CONCAT('010-', LPAD(n * 41 % 10000, 4, '0'), '-', LPAD(n % 10000, 4, '0'))"),
        ("family_name", "VARCHAR(20)", f"CONCAT('fam', {rnd('gf', 3000)})"),
        ("given_name", "VARCHAR(20)", f"CONCAT('giv', {rnd('gg', 3000)})"),
        ("joined_at", "DATETIME", at(300_000)),
    ], ["UNIQUE KEY uk_guests_email (email)"])
    + table("bookings", 1_500_000, [
        ("hotel_id", "BIGINT", skew("bh", 3000, 2)),
        ("guest_id", "BIGINT", skew("bg", 300000, 2)),
        ("confirmation_no", "VARCHAR(16)", "CONCAT('HB', LPAD(n * 7, 10, '0'))"),
        ("state", "VARCHAR(12)", pick("bs", ("CHECKED_OUT", 860), ("CANCELLED", 90), ("RESERVED", 40), ("NO_SHOW", 10))),
        ("source", "VARCHAR(8)", pick("bsr", ("DIRECT", 400), ("OTA", 580), ("CORP", 20))),
        ("check_in", "DATE", day(1_500_000)),
        ("check_out", "DATE", plus(day(1_500_000), "bo", 5) + " + INTERVAL 1 DAY"),
        ("total_price", "INT", f"{skew('bp', 3000, 3)} * 1000"),
        ("booked_at", "DATETIME", at(1_500_000, "2023-11-01")),
        ("modified_at", "DATETIME NULL", nullable("bm", 150, at(1_500_000, "2023-11-03"))),
    ], ["KEY idx_bookings_hotel (hotel_id)"])
    + table("folio_charges", 2_500_000, [
        ("booking_id", "BIGINT", "1 + (n - 1) * 3 DIV 5"),
        ("item", "VARCHAR(10)", pick("fi", ("ROOM", 600), ("FOOD", 250), ("LAUNDRY", 100), ("MINIBAR", 45), ("DAMAGE", 5))),
        ("amount", "INT", f"{uni('fa', 300)} * 100"),
        ("charged_at", "DATETIME", at(2_500_000)),
    ])
    + table("reviews_h", 600_000, [
        ("hotel_id", "BIGINT", skew("rh", 3000, 2)),
        ("guest_id", "BIGINT", uni("rg", 300000)),
        ("rating", "INT", pick("rr", (5, 450), (4, 300), (3, 150), (2, 70), (1, 30))),
        ("comment", "VARCHAR(300)", "REPEAT('nice stay ', 12)"),
        ("replied_at", "DATETIME NULL", nullable("rp", 920, at(600_000, "2024-01-05"))),
        ("written_at", "DATETIME", at(600_000)),
    ], ["KEY idx_reviews_h_hotel (hotel_id)"])
)

LMS = (
    table("students", 250_000, [
        ("handle", "VARCHAR(30)", "CONCAT('stu', n)"),
        ("email", "VARCHAR(80)", "CONCAT('Stu',n,'@Edu.example')"),
        ("country", "VARCHAR(4)", pick("sn", ("KR", 700), ("US", 150), ("JP", 120), ("NZ", 30))),
        ("last_seen_at", "DATETIME NULL", nullable("sl", 900, at(250_000, "2025-01-01", 365))),
        ("created_at", "DATETIME", at(250_000)),
    ], ["UNIQUE KEY uk_students_handle (handle)"])
    + table("courses", 5000, [
        ("instructor_id", "BIGINT", skew("ci", 800)),
        ("title", "VARCHAR(80)", f"CONCAT({word('c1')}, ' ', {word('c2')}, ' course ', n)"),
        ("level", "VARCHAR(8)", pick("cl", ("INTRO", 600), ("MIDDLE", 300), ("ADVANCED", 100))),
        ("published", "INT", f"IF({rnd('cp', 100)} < 85, 1, 0)"),
    ])
    + table("enrollments", 1_500_000, [
        ("student_id", "BIGINT", skew("es", 250000, 2)),
        ("course_id", "BIGINT", skew("ec", 5000, 2)),
        ("state", "VARCHAR(10)", pick("est", ("ACTIVE", 500), ("COMPLETED", 420), ("REFUNDED", 30), ("EXPIRED", 50))),
        ("progress_pct", "INT", rnd("ep", 101)),
        ("paid_amount", "INT", f"{uni('ea', 200)} * 500"),
        ("enrolled_at", "DATETIME", at(1_500_000)),
        ("completed_at", "DATETIME NULL", nullable("ecm", 420, at(1_500_000, "2024-02-01"))),
    ], ["KEY idx_enrollments_course (course_id)"])
    + table("lesson_views", 3_000_000, [
        ("enrollment_id", "BIGINT", "1 + (n - 1) DIV 2"),
        ("lesson_no", "INT", uni("ln", 40)),
        ("watched_sec", "INT", uni("lw", 1800)),
        ("device", "VARCHAR(8)", pick("ld", ("WEB", 550), ("IOS", 250), ("ANDROID", 195), ("TV", 5))),
        ("viewed_at", "DATETIME", at(3_000_000)),
    ])
    + table("submissions", 1_200_000, [
        ("assignment_id", "BIGINT", uni("sa", 30000)),
        ("student_id", "BIGINT", skew("ss", 250000, 2)),
        ("score", "INT NULL", nullable("sc", 930, uni("scv", 100))),
        ("state", "VARCHAR(10)", pick("sst", ("GRADED", 930), ("SUBMITTED", 60), ("RETURNED", 10))),
        ("file_key", "VARCHAR(40)", "CONCAT('sub/', MD5(CONCAT('f', n)))"),
        ("submitted_at", "DATETIME", at(1_200_000)),
    ])
    + table("qna", 400_000, [
        ("course_id", "BIGINT", skew("qc", 5000, 2)),
        ("student_id", "BIGINT", uni("qs", 250000)),
        ("subject", "VARCHAR(120)", f"CONCAT({word('q1')}, ' ', {word('q2')}, ' doubt ', n)"),
        ("answered_at", "DATETIME NULL", nullable("qa", 960, at(400_000, "2024-01-03"))),
        ("asked_at", "DATETIME", at(400_000)),
    ], ["KEY idx_qna_course (course_id)"])
)

BANK = (
    table("holders", 200_000, [
        ("national_hash", "VARCHAR(32)", "MD5(CONCAT('nh', n))"),
        ("name", "VARCHAR(40)", f"CONCAT('holder-', {rnd('hn', 60000)})"),
        ("risk_grade", "INT", pick("rg", (1, 700), (2, 220), (3, 70), (4, 10))),
        ("opened_at", "DATETIME", at(200_000)),
    ])
    + table("bank_accounts", 350_000, [
        ("holder_id", "BIGINT", skew("ah", 200000)),
        ("account_no", "VARCHAR(20)", "CONCAT('', 110000000000 + n * 13)"),
        ("kind", "VARCHAR(8)", pick("ak", ("CHECKING", 650), ("SAVINGS", 300), ("LOAN", 50))),
        ("state", "VARCHAR(8)", pick("as", ("OPEN", 920), ("DORMANT", 60), ("FROZEN", 5), ("CLOSED", 15))),
        ("balance", "BIGINT", f"{skew('ab', 100000, 4)} * 100"),
        ("last_tx_at", "DATETIME NULL", nullable("al", 940, at(350_000, "2025-01-01", 365))),
    ], ["UNIQUE KEY uk_bank_accounts_no (account_no)", "KEY idx_bank_accounts_holder (holder_id)"])
    + table("ledger", 3_000_000, [
        ("account_id", "BIGINT", skew("la", 350000, 2)),
        ("direction", "VARCHAR(3)", pick("ld", ("IN", 480), ("OUT", 520))),
        ("category", "VARCHAR(10)", pick("lc", ("TRANSFER", 500), ("CARD", 350), ("SALARY", 80), ("FEE", 65), ("REVERSAL", 5))),
        ("amount", "BIGINT", f"{skew('lm', 10000, 4)} * 100"),
        ("counterparty_no", "VARCHAR(20)", f"CONCAT('', 110000000000 + {uni('lp', 350000)} * 13)"),
        ("ref_no", "VARCHAR(24)", "CONCAT('TX', LPAD(n, 12, '0'))"),
        ("memo", "VARCHAR(100)", f"CONCAT({word('lm1')}, ' payment ', n % 1000)"),
        ("posted_at", "DATETIME", at(3_000_000)),
    ], ["KEY idx_ledger_account (account_id)"])
    + table("cards", 250_000, [
        ("account_id", "BIGINT", uni("ca", 350000)),
        ("last4", "CHAR(4)", "LPAD(n * 7 % 10000, 4, '0')"),
        ("state", "VARCHAR(8)", pick("cs", ("ACTIVE", 850), ("LOST", 30), ("EXPIRED", 120))),
        ("expires_on", "DATE", day(250_000, "2025-01-01", 1500)),
    ])
    + table("authorizations", 2_000_000, [
        ("card_id", "BIGINT", skew("zc", 250000, 2)),
        ("merchant_code", "VARCHAR(10)", f"CONCAT('M', LPAD({skew('zm', 20000, 3)}, 6, '0'))"),
        ("result", "VARCHAR(10)", pick("zr", ("APPROVED", 955), ("DECLINED", 40), ("REVERSED", 5))),
        ("amount", "INT", f"{skew('za', 3000, 4)} * 100"),
        ("currency", "VARCHAR(3)", pick("zcu", ("KRW", 940), ("USD", 40), ("JPY", 18), ("CHF", 2))),
        ("authorized_at", "DATETIME", at(2_000_000)),
    ])
)

WMS = (
    table("skus", 100_000, [
        ("barcode", "VARCHAR(16)", "CONCAT('880', LPAD(n * 17, 10, '0'))"),
        ("vendor_id", "BIGINT", skew("kv", 1500)),
        ("title", "VARCHAR(80)", f"CONCAT({word('k1')}, ' ', {word('k2')}, ' goods ', n)"),
        ("temp_zone", "VARCHAR(8)", pick("kt", ("AMBIENT", 850), ("COLD", 120), ("FROZEN", 30))),
        ("attrs", "JSON", f"JSON_OBJECT('color', CONCAT('c', {uni('kc', 500)}), 'weight', {uni('kw', 5000)})"),
    ])
    + table("inventory", 1_200_000, [
        ("warehouse_id", "BIGINT", uni("iw", 30)),
        ("sku_id", "BIGINT", uni("is", 100000)),
        ("bin_code", "VARCHAR(12)", f"CONCAT(ELT({uni('ib', 6)},'A','B','C','D','E','F'), '-', LPAD({rnd('ir', 100)}, 3, '0'), '-', LPAD({rnd('il', 50)}, 2, '0'))"),
        ("on_hand", "INT", rnd("io", 200)),
        ("allocated", "INT", rnd("ia", 50)),
        ("expires_on", "DATE NULL", nullable("ie", 300, day(1_200_000, "2025-06-01", 900))),
        ("counted_at", "DATETIME", at(1_200_000)),
    ])
    + table("parcels", 1_000_000, [
        ("warehouse_id", "BIGINT", skew("pw", 30)),
        ("order_ref", "VARCHAR(20)", "CONCAT('PO-', LPAD(n * 3, 10, '0'))"),
        ("waybill", "VARCHAR(20)", "CONCAT('WB', LPAD(n * 11, 12, '0'))"),
        ("stage", "VARCHAR(10)", pick("ps", ("DELIVERED", 940), ("SHIPPED", 35), ("PACKED", 15), ("PICKING", 8), ("HOLD", 2))),
        ("dest_zip", "VARCHAR(6)", f"LPAD({uni('pz', 60000)}, 5, '0')"),
        ("weight_g", "INT", uni("pg", 30000)),
        ("promised_on", "DATE", day(1_000_000, "2024-01-03")),
        ("created_at", "DATETIME", at(1_000_000)),
        ("delivered_at", "DATETIME NULL", nullable("pd", 940, plus(at(1_000_000), "pdd", 96, "HOUR"))),
    ])
    + table("parcel_events", 3_000_000, [
        ("parcel_id", "BIGINT", "1 + (n - 1) DIV 3"),
        ("code", "VARCHAR(10)", pick("ec", ("SCAN", 700), ("LOAD", 150), ("UNLOAD", 140), ("DAMAGE", 2), ("RETURN", 8))),
        ("worker_id", "BIGINT", uni("ew", 4000)),
        ("happened_at", "DATETIME", at(3_000_000)),
    ])
    + table("stock_moves", 2_000_000, [
        ("sku_id", "BIGINT", skew("ms", 100000, 2)),
        ("warehouse_id", "BIGINT", uni("mw", 30)),
        ("reason", "VARCHAR(10)", pick("mr", ("PICK", 700), ("PUTAWAY", 200), ("RETURN", 70), ("ADJUST", 28), ("SCRAP", 2))),
        ("qty", "INT", uni("mq", 100)),
        ("ref_type", "VARCHAR(8)", pick("mt", ("PARCEL", 700), ("INBOUND", 280), ("MANUAL", 20))),
        ("ref_id", "BIGINT", uni("mi", 1000000)),
        ("moved_at", "DATETIME", at(2_000_000)),
    ])
)

HOLDOUT2 = {"hotel": HOTEL, "lms": LMS, "bank": BANK, "wms": WMS}
