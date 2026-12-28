"""holdout9 도메인. 앞의 넷은 금융(예산 집행·신용보증·선불지갑·공모주 청약), 뒤의 넷은 비금융(가전 수리·헌혈·폐기물 수거·경기 기록)이다.
9회차 측정에 쓴 뒤 개발용으로 넘겼다.

앞선 세트와 다른 작성 습관을 섞었다. 날짜와 시각을 나눠 저장(DATE + HHMMSS 정수, 분 단위 정수), 'YYYYMMDD'·'YYYY-MM-DD HH:MM:SS' 문자열,
'2025Q3' 분기 문자열, ISO 주 'YYYYWW', 상태 이력 테이블, ref_type/ref_id 다형 참조, 계층 코드, 대시가 든 UUID 문자열.
"""
from domains_hold4_fin import day, money
from domains_real import at, nullable, pick, rnd, skew, table, uni, word

_UUID = "CONCAT(SUBSTR(MD5(CONCAT('w',n)),1,8),'-',SUBSTR(MD5(CONCAT('w',n)),9,4),'-',SUBSTR(MD5(CONCAT('w',n)),13,4),'-',SUBSTR(MD5(CONCAT('w',n)),17,4),'-',SUBSTR(MD5(CONCAT('w',n)),21,12))"


def fmt_at(rows, mask, extra=""):
    return f"DATE_FORMAT({at(rows)}{extra}, '{mask}')"


BUDGET = (
    table("dept", 3_000, [
        ("dept_code", "VARCHAR(12)", "CONCAT(LPAD(n % 20 + 1, 2, '0'), '-', LPAD(n % 50 + 1, 2, '0'), '-', LPAD(n, 4, '0'))"),
        ("dept_name", "VARCHAR(40)", f"CONCAT({word('bdn')}, ' office ', n)"),
    ], ["UNIQUE KEY uk_dept_code (dept_code)"])
    + table("expense", 2_400_000, [
        ("doc_no", "CHAR(14)", "CONCAT('EX', LPAD(n, 12, '0'))"),
        ("dept_id", "BIGINT", skew("bxd", 3000, 2)),
        ("fiscal_q", "CHAR(6)", "CONCAT(YEAR(" + at(2_400_000) + "), 'Q', QUARTER(" + at(2_400_000) + "))"),
        ("spent_on", "DATE", day(2_400_000)),
        ("amount_won", "BIGINT", skew("bxa", 5000000, 4)),
        ("category", "SMALLINT", pick("bxc", ("110", 400), ("210", 300), ("310", 200), ("410", 90), ("990", 10))),
        ("approver", "VARCHAR(20) NULL", nullable("bxp", 940, f"CONCAT('mgr', {uni('bxpv', 800)})")),
        ("status", "CHAR(2)", pick("bxs", ("PD", 880), ("AP", 70), ("DR", 40), ("RJ", 10))),
    ], ["UNIQUE KEY uk_doc_no (doc_no)", "KEY idx_exp_dept (dept_id, spent_on)", "KEY idx_exp_spent (spent_on)", "KEY idx_exp_q (fiscal_q)"])
    + table("expense_event", 2_800_000, [
        ("expense_id", "BIGINT", "1 + (n - 1) % 2400000"),
        ("ev", "CHAR(2)", "IF(n <= 2400000, 'DR', 'AP')"),
        ("ev_at", "DATETIME", at(2_800_000)),
        ("actor", "INT", uni("bea", 5000)),
    ], ["KEY idx_ev_expense (expense_id, ev_at)", "KEY idx_ev_at (ev_at)", "KEY idx_ev_actor (actor)"])
)

SURETY = (
    table("company", 200_000, [
        ("biz_reg", "CHAR(10)", "LPAD(n * 7919 % 10000000000, 10, '0')"),
        ("ceo", "VARCHAR(40)", f"CONCAT({word('sco')}, ' kim ', n % 40000)"),
        ("industry", "CHAR(5)", f"CONCAT(ELT({uni('sci', 4)}, 'C', 'F', 'G', 'J'), LPAD({uni('sciv', 60)}, 4, '0'))"),
        ("founded", "SMALLINT", f"1970 + {rnd('scf', 55)}"),
    ], ["UNIQUE KEY uk_biz_reg (biz_reg)", "KEY idx_company_industry (industry)"])
    + table("guarantee", 1_800_000, [
        ("gno", "VARCHAR(16)", "CONCAT('G-', YEAR(" + at(1_800_000) + "), '-', LPAD(n, 8, '0'))"),
        ("company_id", "BIGINT", uni("sgc", 200000)),
        ("issued_date", "CHAR(8)", fmt_at(1_800_000, "%Y%m%d")),
        ("expire_date", "CHAR(8)", fmt_at(1_800_000, "%Y%m%d", " + INTERVAL (1 + n % 3) YEAR")),
        ("amt", "DECIMAL(15,0)", money("sga", 100000, 4)),
        ("fee_rate", "DECIMAL(5,3)", f"({rnd('sgr', 2000)} + 500) / 1000"),
        ("state", "VARCHAR(12)", pick("sgs", ("ACTIVE", 700), ("EXPIRED", 270), ("CANCELED", 22), ("SUBROGATED", 8))),
    ], ["UNIQUE KEY uk_gno (gno)", "KEY idx_g_company (company_id)", "KEY idx_g_issued (issued_date)", "KEY idx_g_expire (expire_date)"])
    + table("fee_payment", 2_700_000, [
        ("guarantee_id", "BIGINT", "1 + (n - 1) % 1800000"),
        ("seq", "INT", "1 + (n - 1) DIV 1800000"),
        ("due_on", "DATE", day(2_700_000)),
        ("paid_on", "DATE NULL", nullable("sfp", 950, day(2_700_000, "2024-01-04", 730))),
        ("fee", "DECIMAL(12,0)", money("sff", 3000, 3)),
    ], ["UNIQUE KEY uk_fee (guarantee_id, seq)", "KEY idx_fee_due (due_on)", "KEY idx_fee_paid (paid_on)"])
)

WALLET = (
    table("wallet", 500_000, [
        ("wallet_uuid", "VARCHAR(36)", _UUID),
        ("user_no", "INT", "1000000 + n"),
        ("balance", "BIGINT", skew("wlb", 2000000, 4)),
        ("closed_at", "DATETIME NULL", nullable("wlc", 30, at(500_000))),
        ("grade", "TINYINT", pick("wlg", ("1", 800), ("2", 150), ("3", 45), ("9", 5))),
    ], ["UNIQUE KEY uk_wallet_uuid (wallet_uuid)", "UNIQUE KEY uk_user_no (user_no)"])
    + table("wallet_tx", 2_800_000, [
        ("wallet_id", "BIGINT", skew("wtw", 500000, 2)),
        ("tx_date", "DATE", day(2_800_000)),
        ("tx_time", "INT", "CAST(" + fmt_at(2_800_000, "%H%i%s") + " AS UNSIGNED)"),
        ("ttype", "CHAR(3)", pick("wtt", ("PAY", 700), ("CHG", 220), ("TRF", 70), ("REF", 10))),
        ("amount", "BIGINT", skew("wta", 300000, 3)),
        ("merchant_id", "BIGINT NULL", nullable("wtm", 700, skew("wtmv", 50000, 2))),
        ("ref_type", "VARCHAR(8)", pick("wtr", ("ORDER", 700), ("COUPON", 180), ("EVENT", 120))),
        ("ref_id", "BIGINT", uni("wti", 900000)),
    ], ["KEY idx_tx_wallet (wallet_id, tx_date)", "KEY idx_tx_date (tx_date, tx_time)", "KEY idx_tx_merchant (merchant_id)", "KEY idx_tx_ref (ref_type, ref_id)"])
    + table("merchant", 50_000, [
        ("mname", "VARCHAR(40)", f"CONCAT({word('wmn')}, ' shop ', n)"),
        ("mcc", "CHAR(4)", pick("wmc", ("5812", 400), ("5411", 350), ("5999", 240), ("7995", 10))),
    ], ["KEY idx_merchant_mcc (mcc)"])
    + table("coupon", 1_500_000, [
        ("wallet_id", "BIGINT", uni("wcw", 500000)),
        ("code", "VARCHAR(12)", "CONCAT('CP', LPAD(n, 9, '0'))"),
        ("used_yn", "CHAR(1)", pick("wcu", ("Y", 600), ("N", 400))),
        ("expires_on", "DATE", day(1_500_000, "2024-03-01", 800)),
    ], ["UNIQUE KEY uk_coupon_code (code)", "KEY idx_coupon_wallet (wallet_id)", "KEY idx_coupon_expires (expires_on)"])
)

IPO = (
    table("investor", 400_000, [
        ("investor_no", "VARCHAR(12)", "CONCAT('IV', LPAD(n, 8, '0'))"),
        ("birth_year", "SMALLINT", f"1945 + {rnd('iby', 62)}"),
        ("region", "VARCHAR(10)", pick("irg", ("SEOUL", 450), ("GYEONGGI", 300), ("BUSAN", 240), ("SEJONG", 10))),
    ], ["UNIQUE KEY uk_investor_no (investor_no)"])
    + table("offering", 2_000, [
        ("stock_cd", "CHAR(6)", "LPAD(n * 13 % 1000000, 6, '0')"),
        ("market", "VARCHAR(8)", "ELT(1 + n % 2, 'KOSPI', 'KOSDAQ')"),
        ("open_on", "DATE", day(2_000)),
        ("offer_price", "INT", f"(1 + {rnd('iop', 100)}) * 1000"),
    ], ["UNIQUE KEY uk_stock_cd (stock_cd)"])
    + table("subscription", 2_600_000, [
        ("offering_id", "BIGINT", skew("iso", 2000, 2)),
        ("investor_no", "VARCHAR(12)", f"CONCAT('IV', LPAD({uni('isi', 400000)}, 8, '0'))"),
        ("broker", "CHAR(3)", f"LPAD({uni('isb', 30)}, 3, '0')"),
        ("qty", "INT", f"10 * {skew('isq', 1000, 4)}"),
        ("deposit", "DECIMAL(15,0)", money("isd", 100000, 4)),
        ("applied_at", "VARCHAR(19)", fmt_at(2_600_000, "%Y-%m-%d %H:%i:%s")),
        ("channel", "CHAR(1)", pick("isc", ("M", 750), ("H", 200), ("B", 45), ("T", 5))),
        ("cancel_flag", "TINYINT", pick("isx", ("0", 980), ("1", 20))),
    ], ["KEY idx_sub_offering (offering_id, investor_no)", "KEY idx_sub_investor (investor_no)", "KEY idx_sub_applied (applied_at)"])
    + table("allotment", 2_000_000, [
        ("subscription_id", "BIGINT", "n"),
        ("alloc_qty", "INT", skew("ialq", 200, 4)),
        ("refund_amt", "DECIMAL(15,0)", money("iar", 100000, 4)),
        ("refunded_on", "DATE NULL", nullable("iarn", 960, day(2_000_000, "2024-01-05", 730))),
    ], ["UNIQUE KEY uk_allot_sub (subscription_id)", "KEY idx_allot_refunded (refunded_on)"])
)

REPAIR = (
    table("product", 1_500_000, [
        ("serial_no", "VARCHAR(16)", "CONCAT('SR-', LPAD(n, 10, '0'))"),
        ("model", "VARCHAR(12)", f"CONCAT(ELT({uni('rpm', 4)}, 'TV', 'AC', 'WM', 'RF'), '-', LPAD({skew('rpmv', 200, 2)}, 4, '0'))"),
        ("sold_on", "DATE", day(1_500_000, "2020-01-01", 2100)),
    ], ["UNIQUE KEY uk_serial_no (serial_no)", "KEY idx_product_model (model)", "KEY idx_product_sold (sold_on)"])
    + table("work_order", 2_000_000, [
        ("product_id", "BIGINT", uni("rwp", 1500000)),
        ("received_at", "DATETIME", at(2_000_000)),
        ("closed_at", "DATETIME NULL", nullable("rwc", 960, at(2_000_000) + f" + INTERVAL {skew('rwcv', 2500000, 3)} SECOND")),
        ("week_no", "CHAR(6)", fmt_at(2_000_000, "%x%v")),
        ("tech_id", "INT", uni("rwt", 4000)),
        ("symptom", "VARCHAR(40)", f"CONCAT({word('rws1')}, ' ', ELT({uni('rws2', 4)}, 'noise', 'leak', 'power', 'screen'))"),
        ("warranty", "CHAR(1)", pick("rww", ("Y", 650), ("N", 350))),
        ("cost", "INT", skew("rwk", 800000, 4)),
    ], ["KEY idx_wo_product (product_id)", "KEY idx_wo_received (received_at)", "KEY idx_wo_tech (tech_id, received_at)", "KEY idx_wo_week (week_no)", "KEY idx_wo_closed (closed_at)"])
    + table("part_use", 2_800_000, [
        ("order_id", "BIGINT", "1 + (n - 1) % 2000000"),
        ("part_no", "VARCHAR(10)", f"CONCAT('P', LPAD({skew('rpp', 5000, 3)}, 7, '0'))"),
        ("qty", "INT", skew("rpq", 10, 4)),
        ("unit_price", "INT", skew("rpu", 200000, 3)),
    ], ["KEY idx_part_order (order_id)", "KEY idx_part_no (part_no)"])
)

BLOOD = (
    table("donor", 600_000, [
        ("donor_code", "VARCHAR(10)", "CONCAT('D', LPAD(n, 8, '0'))"),
        ("abo", "VARCHAR(2)", pick("dab", ("A", 340), ("O", 280), ("B", 270), ("AB", 110))),
        ("rh", "CHAR(1)", pick("drh", ("+", 995), ("-", 5))),
        ("birth_on", "DATE", day(600_000, "1960-01-01", 17000)),
        ("zip", "CHAR(5)", "LPAD(n * 37 % 100000, 5, '0')"),
    ], ["UNIQUE KEY uk_donor_code (donor_code)", "KEY idx_donor_birth (birth_on)", "KEY idx_donor_zip (zip)"])
    + table("donation", 2_000_000, [
        ("donor_id", "BIGINT", skew("ddn", 600000, 2)),
        ("center_id", "SMALLINT", uni("ddc", 150)),
        ("donated_on", "DATE", day(2_000_000)),
        ("start_min", "SMALLINT", f"540 + {rnd('dds', 660)}"),
        ("volume", "SMALLINT", pick("ddv", ("400", 600), ("320", 300), ("500", 95), ("250", 5))),
        ("kind", "VARCHAR(8)", pick("ddk", ("WHOLE", 650), ("PLASMA", 250), ("PLT", 100))),
    ], ["KEY idx_don_donor (donor_id, donated_on)", "KEY idx_don_day (donated_on)", "KEY idx_don_center (center_id, donated_on)"])
    + table("blood_unit", 2_600_000, [
        ("donation_id", "BIGINT", "1 + (n - 1) % 2000000"),
        ("unit_no", "CHAR(14)", "CONCAT('U', LPAD(n, 13, '0'))"),
        ("expires_on", "DATE", day(2_600_000, "2024-02-05", 730)),
        ("status", "VARCHAR(8)", pick("dus", ("USED", 930), ("DISCARD", 40), ("STOCK", 28), ("RECALL", 2))),
        ("hospital_id", "INT NULL", nullable("duh", 930, skew("duhv", 3000, 2))),
    ], ["UNIQUE KEY uk_unit_no (unit_no)", "KEY idx_unit_donation (donation_id)", "KEY idx_unit_expires (expires_on)", "KEY idx_unit_hospital (hospital_id)"])
)

WASTE = (
    table("bin", 300_000, [
        ("bin_tag", "VARCHAR(12)", "CONCAT('B', LPAD(n, 9, '0'))"),
        ("district", "SMALLINT", uni("wbd", 400)),
        ("kind", "CHAR(1)", pick("wbk", ("G", 450), ("R", 350), ("F", 195), ("H", 5))),
        ("geocell", "VARCHAR(8)", f"LEFT(MD5(CONCAT('gc', {uni('wbg', 40000)})), 8)"),
    ], ["UNIQUE KEY uk_bin_tag (bin_tag)", "KEY idx_bin_district (district)", "KEY idx_bin_geocell (geocell)"])
    + table("pickup", 2_800_000, [
        ("bin_id", "BIGINT", uni("wpb", 300000)),
        ("truck_no", "VARCHAR(8)", f"CONCAT('TR', LPAD({uni('wpt', 900)}, 4, '0'))"),
        ("picked_at", "DATETIME", at(2_800_000)),
        ("weight_g", "INT", skew("wpw", 120000, 2)),
        ("skipped", "TINYINT", pick("wps", ("0", 975), ("1", 25))),
        ("note", "VARCHAR(40) NULL", nullable("wpn", 20, "ELT(1 + n % 4, 'blocked road', 'overflow', 'broken lid', 'wrong waste')")),
    ], ["KEY idx_pickup_bin (bin_id, picked_at)", "KEY idx_pickup_at (picked_at)", "KEY idx_pickup_truck (truck_no, picked_at)"])
    + table("complaint", 900_000, [
        ("bin_id", "BIGINT", skew("wcb", 300000, 2)),
        ("opened_at", "DATETIME", at(900_000)),
        ("closed_at", "DATETIME NULL", nullable("wcc", 950, at(900_000) + f" + INTERVAL {skew('wccv', 900000, 3)} SECOND")),
        ("ctype", "CHAR(2)", pick("wct", ("SM", 450), ("OV", 350), ("MS", 190), ("FR", 10))),
    ], ["KEY idx_comp_bin (bin_id)", "KEY idx_comp_opened (opened_at)", "KEY idx_comp_closed (closed_at)"])
)

LEAGUE = (
    table("team", 200, [
        ("code", "CHAR(3)", "LPAD(n, 3, '0')"),
        ("city", "VARCHAR(20)", "ELT(1 + n % 5, 'seoul', 'busan', 'daegu', 'incheon', 'daejeon')"),
    ], ["UNIQUE KEY uk_team_code (code)"])
    + table("player", 100_000, [
        ("reg_no", "VARCHAR(10)", "CONCAT('R', LPAD(n, 7, '0'))"),
        ("pname", "VARCHAR(40)", f"CONCAT({word('lpn')}, ' ', n % 20000)"),
        ("team_id", "BIGINT", uni("lpt", 200)),
        ("pos", "CHAR(2)", pick("lpp", ("GD", 400), ("FW", 350), ("CT", 240), ("MG", 10))),
    ], ["UNIQUE KEY uk_reg_no (reg_no)", "KEY idx_player_team (team_id)", "KEY idx_player_name (pname)"])
    + table("game", 600_000, [
        ("season", "SMALLINT", "YEAR(" + at(600_000, "2016-01-01", 3650) + ")"),
        ("home_id", "BIGINT", uni("lgh", 200)),
        ("away_id", "BIGINT", uni("lga", 200)),
        ("played_on", "DATE", day(600_000, "2016-01-01", 3650)),
        ("home_score", "SMALLINT", f"50 + {rnd('lghs', 70)}"),
        ("away_score", "SMALLINT", f"50 + {rnd('lgas', 70)}"),
    ], ["KEY idx_game_home (home_id, played_on)", "KEY idx_game_away (away_id, played_on)", "KEY idx_game_day (played_on)", "KEY idx_game_season (season)"])
    + table("appearance", 2_800_000, [
        ("game_id", "BIGINT", "1 + (n - 1) % 600000"),
        ("player_id", "BIGINT", uni("lap", 100000)),
        ("minutes", "TINYINT", f"{rnd('lam', 49)}"),
        ("points", "SMALLINT", skew("laq", 60, 3)),
        ("fouls", "TINYINT", pick("laf", ("0", 300), ("1", 300), ("2", 200), ("3", 130), ("4", 55), ("5", 15))),
    ], ["KEY idx_app_game (game_id)", "KEY idx_app_player (player_id)"])
)

HOLDOUT9 = {"budget": BUDGET, "surety": SURETY, "wallet": WALLET, "ipo": IPO,
            "repair": REPAIR, "blood": BLOOD, "waste": WASTE, "league": LEAGUE}
