"""개발용 새 도메인 lending(여신: 신청·대출·상환 일정·연체 관리). 규칙을 고치는 쪽이 봐도 된다."""
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def day(rows, start="2024-01-01", days=730):
    return f"DATE({at(rows, start, days)})"


def money(salt, top, power=3):
    return f"({skew(salt, top, power)} * 1000 + {rnd(salt + 'c', 100)} / 100)"


LENDING = (
    table("loan_apply", 600_000, [
        ("borrower_id", "BIGINT", skew("ab", 200000, 2)),
        ("apply_no", "VARCHAR(16)", "CONCAT('AP', LPAD(n * 3, 10, '0'))"),
        ("state", "VARCHAR(10)", pick("as", ("APPROVED", 600), ("REJECTED", 370), ("REVIEW", 30))),
        ("amount", "DECIMAL(15,2)", money("aa", 100000)),
        ("credit_score", "INT NULL", nullable("ac", 950, uni("acv", 1000))),
        ("applied_at", "DATETIME(3)", at(600_000) + " + INTERVAL (n % 1000) * 1000 MICROSECOND"),
        ("decided_at", "DATETIME NULL", nullable("ad", 970, at(600_000, "2024-01-02"))),
    ], ["UNIQUE KEY uk_loan_apply_no (apply_no)", "KEY idx_loan_apply_borrower (borrower_id)", "KEY idx_loan_apply_at (applied_at)"])
    + table("loan", 300_000, [
        ("borrower_id", "BIGINT", skew("lb", 200000, 2)),
        ("loan_no", "VARCHAR(16)", "CONCAT('LN', LPAD(n * 11, 10, '0'))"),
        ("product", "VARCHAR(10)", pick("lp", ("CREDIT", 600), ("MORTGAGE", 200), ("JEONSE", 150), ("AUTO", 50))),
        ("state", "VARCHAR(12)", pick("ls", ("NORMAL", 900), ("OVERDUE", 25), ("PAID_OFF", 70), ("WRITTEN_OFF", 5))),
        ("principal", "DECIMAL(15,2)", money("lpr", 100000)),
        ("rate", "DECIMAL(5,3)", f"3 + {rnd('lr', 12000)} / 1000"),
        ("started_on", "DATE", day(300_000, "2020-01-01", 2100)),
    ], ["UNIQUE KEY uk_loan_no (loan_no)", "KEY idx_loan_borrower (borrower_id)", "KEY idx_loan_started (started_on)"])
    + table("repay_sched", 3_000_000, [
        ("loan_id", "BIGINT", "1 + (n - 1) % 300000"),
        ("seq", "INT", "1 + (n - 1) DIV 300000"),
        ("due_date", "DATE", "DATE('2025-06-25') + INTERVAL ((n - 1) DIV 300000) MONTH"),
        ("principal_due", "DECIMAL(15,2)", money("rp", 3000)),
        ("interest_due", "DECIMAL(15,2)", money("ri", 500)),
        ("paid_at", "DATETIME NULL", f"IF(n <= 1800000 AND {rnd('rpd', 1000)} < 985, {at(3_000_000, '2025-06-20', 180)}, NULL)"),
        ("paid_amt", "DECIMAL(15,2) NULL", nullable("rpa", 600, money("rpv", 3500))),
    ], ["KEY idx_repay_loan (loan_id, seq)", "KEY idx_repay_due (due_date)"])
    + table("collection_log", 500_000, [
        ("loan_id", "BIGINT", skew("cl", 300000, 3)),
        ("action", "VARCHAR(8)", pick("ca", ("SMS", 600), ("CALL", 350), ("VISIT", 40), ("LEGAL", 10))),
        ("note", "VARCHAR(200) NULL", nullable("cn", 500, f"CONCAT({word('cw')}, ' note ', n % 1000)")),
        ("acted_at", "DATETIME", at(500_000)),
    ], ["KEY idx_collection_loan (loan_id)", "KEY idx_collection_at (acted_at)"])
)

DEV2 = {"lending": LENDING}
