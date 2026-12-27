"""holdout7 도메인. 앞의 넷은 금융(급여 지급·증권 수탁·전자세금계산서·P2P 대출), 뒤의 넷은 비금융(검사실·컨테이너 항만·스마트팜·영화관)이다.
7회차 측정에 쓴 뒤 개발용으로 넘겼다.

앞선 세트와 다른 작성 습관을 섞었다. 정수 연월(YYYYMM)·정수 일자(YYYYMMDD), 비트 플래그, 1/2 구분 코드,
월별 스냅샷, 정정본이 원본을 가리키는 자기 참조, 0으로 채운 식별 문자열.
"""
from domains_hold4_fin import day, money, ms
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def ymd_int(expr):
    return f"CAST(DATE_FORMAT({expr}, '%Y%m%d') AS UNSIGNED)"


PAYROLL = (
    table("employee", 200_000, [
        ("emp_no", "VARCHAR(10)", "CONCAT('E', LPAD(n, 8, '0'))"),
        ("dept_cd", "VARCHAR(6)", "CONCAT('D', LPAD(n % 400, 4, '0'))"),
        ("hired_ymd", "INT", ymd_int(at(200_000, "2010-01-01", 5800))),
        ("grade", "TINYINT", pick("pag", ("1", 400), ("2", 300), ("3", 200), ("4", 90), ("5", 10))),
        ("flags", "INT", rnd("paf", 16)),
        ("bank_acct", "VARCHAR(20)", "CONCAT(LPAD(n * 17 % 1000, 3, '0'), '-', LPAD(n * 31 % 100000000, 8, '0'))"),
    ], ["UNIQUE KEY uk_emp_no (emp_no)", "KEY idx_emp_dept (dept_cd)", "KEY idx_emp_acct (bank_acct)"])
    + table("payslip", 2_400_000, [
        ("employee_id", "BIGINT", "1 + (n - 1) % 200000"),
        ("pay_ym", "INT", "202501 + (n - 1) DIV 200000"),
        ("base_amt", "DECIMAL(15,0)", money("pab", 90000, 2)),
        ("ot_amt", "DECIMAL(15,0) NULL", nullable("pao", 300, money("paov", 9000))),
        ("deduct_amt", "DECIMAL(15,0)", money("pad", 20000)),
        ("status_cd", "CHAR(1)", pick("pas", ("P", 960), ("H", 30), ("C", 10))),
        ("paid_at", "DATETIME", "TIMESTAMP('2025-01-25 09:00:00') + INTERVAL ((n - 1) DIV 200000) MONTH + INTERVAL (n % 36000) SECOND"),
    ], ["KEY idx_slip_emp (employee_id, pay_ym)", "KEY idx_slip_ym (pay_ym)", "KEY idx_slip_paid (paid_at)"])
)

CUSTODY = (
    table("sec_account", 150_000, [
        ("acct_no", "VARCHAR(14)", "CONCAT('27', LPAD(n, 10, '0'))"),
        ("owner_name", "VARCHAR(40)", f"CONCAT({word('cuo')}, ' holder ', n % 70000)"),
        ("tier", "CHAR(1)", pick("cut", ("C", 700), ("B", 230), ("A", 65), ("S", 5))),
        ("opened_on", "DATE", day(150_000, "2015-01-01", 3600)),
    ], ["UNIQUE KEY uk_acct_no (acct_no)", "KEY idx_acct_owner (owner_name)"])
    + table("sec_trade", 2_200_000, [
        ("account_id", "BIGINT", skew("cua", 150000, 2)),
        ("isin", "CHAR(12)", f"CONCAT('KR7', LPAD({skew('cui', 3000, 2)}, 9, '0'))"),
        ("side", "TINYINT", pick("cus", ("1", 520), ("2", 480))),
        ("qty", "INT", skew("cuq", 10000, 4)),
        ("price", "DECIMAL(12,2)", money("cup", 3000, 2)),
        ("ordered_at", "DATETIME(3)", ms(2_200_000)),
        ("state", "VARCHAR(10)", pick("cuz", ("SETTLED", 960), ("PENDING", 30), ("FAILED", 8), ("HELD", 2))),
    ], ["KEY idx_trade_acct (account_id, ordered_at)", "KEY idx_trade_isin (isin, ordered_at)", "KEY idx_trade_at (ordered_at)"])
    + table("position_snap", 2_400_000, [
        ("account_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("snap_on", "DATE", "DATE('2025-01-31') + INTERVAL ((n - 1) DIV 200000) MONTH"),
        ("isin", "CHAR(12)", f"CONCAT('KR7', LPAD({uni('cpi', 3000)}, 9, '0'))"),
        ("qty", "INT", rnd("cpq", 5000)),
        ("eval_amt", "DECIMAL(18,0)", money("cpe", 100000, 4)),
    ], ["KEY idx_snap_acct (account_id, snap_on)", "KEY idx_snap_on (snap_on)"])
)

INVOICE = (
    table("company", 100_000, [
        ("corp_no", "VARCHAR(10)", "LPAD(n * 7919 % 10000000000, 10, '0')"),
        ("corp_name", "VARCHAR(60)", f"CONCAT({word('ivn')}, ' corp ', n)"),
        ("sector", "CHAR(2)", pick("ivs", ("MF", 400), ("SV", 350), ("RT", 240), ("GV", 10))),
    ], ["UNIQUE KEY uk_corp_no (corp_no)", "KEY idx_corp_name (corp_name)"])
    + table("tax_invoice", 2_400_000, [
        ("issue_no", "VARCHAR(24)", "CONCAT(DATE_FORMAT(" + at(2_400_000) + ", '%Y%m%d'), '-', LPAD(n, 10, '0'))"),
        ("supplier_id", "BIGINT", skew("ivp", 100000, 2)),
        ("buyer_id", "BIGINT", uni("ivb", 100000)),
        ("issued_at", "DATETIME", at(2_400_000)),
        ("write_ym", "CHAR(6)", "DATE_FORMAT(" + at(2_400_000) + ", '%Y%m')"),
        ("supply_amt", "DECIMAL(15,0)", money("iva", 100000, 4)),
        ("tax_amt", "DECIMAL(15,0)", money("ivt", 10000, 4)),
        ("status", "TINYINT", pick("ivz", ("1", 950), ("2", 35), ("3", 12), ("9", 3))),
        ("amended_of", "BIGINT NULL", nullable("ivm", 20, uni("ivmv", 2400000))),
    ], ["UNIQUE KEY uk_issue_no (issue_no)", "KEY idx_inv_supplier (supplier_id, issued_at)", "KEY idx_inv_buyer (buyer_id)", "KEY idx_inv_issued (issued_at)"])
)

P2P = (
    table("loan", 100_000, [
        ("loan_no", "VARCHAR(14)", "CONCAT('PL-', LPAD(n, 9, '0'))"),
        ("borrower_id", "BIGINT", uni("plb", 60000)),
        ("product", "VARCHAR(8)", pick("plp", ("CREDIT", 550), ("ESTATE", 300), ("SCF", 140), ("ART", 10))),
        ("rate", "DECIMAL(5,2)", f"({rnd('plr', 1500)} + 500) / 100"),
        ("goal_amt", "DECIMAL(15,0)", f"{uni('plg', 500)} * 1000000"),
        ("opened_on", "DATE", day(100_000)),
        ("state", "VARCHAR(8)", pick("pls", ("REPAY", 700), ("DONE", 260), ("LATE", 30), ("DEFAULT", 10))),
    ], ["UNIQUE KEY uk_loan_no (loan_no)", "KEY idx_loan_borrower (borrower_id)", "KEY idx_loan_opened (opened_on)"])
    + table("invest", 2_200_000, [
        ("loan_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("investor_id", "BIGINT", skew("pli", 200000, 2)),
        ("amt", "DECIMAL(15,0)", f"{skew('pla', 1000, 4)} * 10000"),
        ("invested_at", "DATETIME", at(2_200_000)),
        ("canceled", "CHAR(1)", pick("plc", ("N", 985), ("Y", 15))),
    ], ["KEY idx_invest_loan (loan_id)", "KEY idx_invest_investor (investor_id, invested_at)", "KEY idx_invest_at (invested_at)"])
    + table("repay", 2_400_000, [
        ("loan_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("round_no", "INT", "1 + (n - 1) DIV 100000"),
        ("due_ymd", "INT", ymd_int("DATE('2024-01-10') + INTERVAL ((n - 1) DIV 100000) MONTH + INTERVAL (n % 18) DAY")),
        ("paid_ymd", "INT NULL", nullable("plq", 940, ymd_int("DATE('2024-01-11') + INTERVAL ((n - 1) DIV 100000) MONTH + INTERVAL (n % 18) DAY"))),
        ("principal", "DECIMAL(15,0)", money("plpr", 5000)),
        ("interest", "DECIMAL(15,0)", money("plin", 900)),
    ], ["KEY idx_repay_loan (loan_id, round_no)", "KEY idx_repay_due (due_ymd)"])
)

LAB = (
    table("patient", 400_000, [
        ("chart_no", "VARCHAR(10)", "LPAD(n, 8, '0')"),
        ("pname", "VARCHAR(40)", f"CONCAT({word('lbn')}, '-', n % 90000)"),
        ("birth_ymd", "CHAR(8)", "DATE_FORMAT(DATE('1940-01-01') + INTERVAL " + rnd("lbb", 29000) + " DAY, '%Y%m%d')"),
        ("sex", "CHAR(1)", pick("lbs", ("F", 510), ("M", 490))),
    ], ["UNIQUE KEY uk_chart (chart_no)", "KEY idx_patient_name (pname)", "KEY idx_patient_birth (birth_ymd)"])
    + table("lab_order", 1_800_000, [
        ("patient_id", "BIGINT", skew("lbp", 400000, 2)),
        ("ordered_at", "DATETIME", at(1_800_000)),
        ("dept", "VARCHAR(6)", pick("lbd", ("IM", 500), ("GS", 250), ("ER", 230), ("NM", 20))),
        ("urgent", "TINYINT", f"IF({rnd('lbu', 1000)} < 40, 1, 0)"),
        ("barcode", "VARCHAR(14)", "CONCAT('LB', LPAD(n, 10, '0'))"),
    ], ["KEY idx_order_patient (patient_id, ordered_at)", "KEY idx_order_at (ordered_at)", "KEY idx_order_barcode (barcode)"])
    + table("lab_result", 2_800_000, [
        ("order_id", "BIGINT", "1 + (n - 1) % 1800000"),
        ("item_cd", "VARCHAR(8)", f"CONCAT('L', LPAD({skew('lbi', 300, 2)}, 4, '0'))"),
        ("val", "DECIMAL(10,2)", f"{rnd('lbv', 100000)} / 100"),
        ("ref_high", "DECIMAL(10,2)", f"900 + {rnd('lbh', 100)}"),
        ("flag", "CHAR(1) NULL", nullable("lbf", 60, pick("lbfv", ("H", 600), ("L", 390), ("P", 10)))),
        ("reported_at", "DATETIME NULL", nullable("lbr", 970, at(2_800_000))),
    ], ["KEY idx_result_order (order_id)", "KEY idx_result_item (item_cd, reported_at)", "KEY idx_result_reported (reported_at)"])
)

HARBOR = (
    table("vessel", 5_000, [
        ("imo", "CHAR(7)", "CAST(9000000 + n AS CHAR)"),
        ("flag_cd", "CHAR(2)", pick("hbf", ("KR", 400), ("PA", 350), ("LR", 230), ("MT", 20))),
    ], ["UNIQUE KEY uk_imo (imo)"])
    + table("cntr_move", 2_500_000, [
        ("vessel_id", "BIGINT", skew("hbv", 5000, 2)),
        ("cntr_no", "CHAR(11)", f"CONCAT(ELT({uni('hbo', 4)}, 'MSKU', 'HDMU', 'ONEY', 'CMAU'), LPAD({rnd('hbn', 200000)}, 7, '0'))"),
        ("move_kind", "VARCHAR(6)", pick("hbk", ("IN", 450), ("OUT", 440), ("SHIFT", 105), ("DAMAGE", 5))),
        ("block", "CHAR(3)", f"CONCAT(ELT({uni('hbl', 6)}, 'A', 'B', 'C', 'D', 'E', 'R'), LPAD({uni('hblv', 40)}, 2, '0'))"),
        ("moved_at", "DATETIME(3)", ms(2_500_000)),
        ("weight_kg", "INT", f"2000 + {skew('hbw', 30000, 2)}"),
        ("seal_no", "VARCHAR(10) NULL", nullable("hbs", 970, "CONCAT('S', LPAD(n % 1000000, 6, '0'))")),
    ], ["KEY idx_move_cntr (cntr_no, moved_at)", "KEY idx_move_vessel (vessel_id, moved_at)", "KEY idx_move_at (moved_at)"])
    + table("booking", 600_000, [
        ("booking_no", "VARCHAR(12)", "CONCAT('BK', LPAD(n, 9, '0'))"),
        ("shipper_id", "BIGINT", skew("hbh", 20000, 2)),
        ("pod", "CHAR(5)", pick("hbp", ("USLAX", 400), ("CNSHA", 350), ("NLRTM", 240), ("CLVAP", 10))),
        ("eta", "DATE", day(600_000)),
        ("teu", "INT", skew("hbt", 40, 3)),
    ], ["UNIQUE KEY uk_booking_no (booking_no)", "KEY idx_booking_shipper (shipper_id)", "KEY idx_booking_eta (eta)"])
)

FARM = (
    table("device", 20_000, [
        ("serial_cd", "VARCHAR(12)", "CONCAT('SN', LPAD(n, 8, '0'))"),
        ("farm_id", "BIGINT", uni("fmf", 2000)),
        ("kind", "VARCHAR(8)", pick("fmk", ("TEMP", 450), ("HUMID", 350), ("SOIL", 180), ("CO2", 20))),
    ], ["UNIQUE KEY uk_serial (serial_cd)", "KEY idx_device_farm (farm_id)"])
    + table("reading", 2_800_000, [
        ("device_id", "BIGINT", uni("fmd", 20000)),
        ("read_at", "DATETIME", at(2_800_000)),
        ("val", "DECIMAL(8,2)", f"{rnd('fmv', 10000)} / 100"),
        ("quality", "TINYINT", pick("fmq", ("0", 940), ("1", 50), ("2", 8), ("3", 2))),
    ], ["KEY idx_reading_device (device_id, read_at)", "KEY idx_reading_at (read_at)"])
    + table("alarm", 900_000, [
        ("device_id", "BIGINT", skew("fma", 20000, 2)),
        ("raised_at", "DATETIME", at(900_000)),
        ("cleared_at", "DATETIME NULL", nullable("fmc", 970, at(900_000, "2024-01-02", 730))),
        ("level", "INT", f"1 + FLOOR(POW({rnd('fml', 1000)} / 1000, 4) * 5)"),
        ("memo", "VARCHAR(60)", f"CONCAT({word('fmm1')}, ' ', {word('fmm2')}, ' ', n % 3000)"),
    ], ["KEY idx_alarm_device (device_id, raised_at)", "KEY idx_alarm_raised (raised_at)"])
)

CINEMA = (
    table("screening", 200_000, [
        ("movie_id", "BIGINT", skew("cnm", 2000, 2)),
        ("screen_id", "BIGINT", uni("cns", 600)),
        ("starts_at", "DATETIME", at(200_000)),
    ], ["KEY idx_screening_movie (movie_id, starts_at)", "KEY idx_screening_start (starts_at)"])
    + table("member", 400_000, [
        ("email", "VARCHAR(60)", "CONCAT('fan', n, '@box', n % 30, '.test')"),
        ("mobile", "VARCHAR(16)", "CONCAT('010', LPAD(n * 53 % 100000000, 8, '0'))"),
        ("points", "INT", skew("cnp", 100000, 4)),
        ("joined_on", "DATE", day(400_000, "2018-01-01", 2900)),
    ], ["UNIQUE KEY uk_member_email (email)", "KEY idx_member_mobile (mobile)"])
    + table("ticket", 2_600_000, [
        ("screening_id", "BIGINT", "1 + (n - 1) % 200000"),
        ("member_id", "BIGINT NULL", nullable("cnb", 800, skew("cnbv", 400000, 2))),
        ("seat", "VARCHAR(4)", f"CONCAT(ELT({uni('cnr', 10)}, 'A','B','C','D','E','F','G','H','I','J'), {uni('cnc', 20)})"),
        ("sold_at", "DATETIME", at(2_600_000)),
        ("price", "INT", pick("cnpr", ("14000", 600), ("10000", 300), ("7000", 90), ("25000", 10))),
        ("channel", "VARCHAR(6)", pick("cnh", ("APP", 600), ("WEB", 250), ("KIOSK", 145), ("GROUP", 5))),
        ("refunded_at", "DATETIME NULL", nullable("cnf", 25, at(2_600_000, "2024-01-02", 730))),
    ], ["KEY idx_ticket_screening (screening_id, seat)", "KEY idx_ticket_member (member_id)", "KEY idx_ticket_sold (sold_at)"])
)

HOLDOUT7 = {"payroll": PAYROLL, "custody": CUSTODY, "invoice": INVOICE, "p2p": P2P,
            "lab": LAB, "harbor": HARBOR, "farm": FARM, "cinema": CINEMA}
