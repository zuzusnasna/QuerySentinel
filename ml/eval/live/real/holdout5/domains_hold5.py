"""holdout5 도메인. 앞의 넷은 금융(보험·외화송금·퇴직연금·전표), 뒤의 넷은 비금융이다. 규칙을 고치는 쪽은 열지 않는다.

도메인마다 '주체' 표와 '내역' 표 하나씩이고 이름·값·크기만 다르다. NULL, 중복 참조번호, 소수 금액, 밀리초 시각을 섞었다.
"""
from dataclasses import dataclass

from domains_hold4_fin import day, money, ms
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


@dataclass(frozen=True)
class Spec:
    name: str
    finance: bool
    parent: str
    code: str
    grp: str
    grps: tuple  # (값, 천분율), 마지막이 드문 값
    fact: str
    fk: str
    amount: str
    extra: str  # NULL이 있는 금액
    state: str
    states: tuple  # 첫 값이 흔하고 마지막이 드물다
    chan: str
    chans: tuple
    at: str
    done: str  # NULL이 있는 시각
    ref: str
    link: str  # NULL이 있는 자기 참조
    parents: int
    facts: int


SPECS = (
    Spec("insurance", True, "policyholder", "holder_no", "tier", (("BASIC", 850), ("GOLD", 130), ("VIP", 20)),
         "premium", "holder_id", "premium_amt", "discount_amt", "pay_state", (("PAID", 930), ("UNPAID", 50), ("LAPSED", 15), ("REFUND", 5)),
         "method", (("AUTO", 700), ("CARD", 220), ("BANK", 80)), "billed_at", "paid_at", "receipt_no", "refund_of", 200_000, 2_200_000),
    Spec("remit", True, "sender", "sender_no", "kyc_level", (("L1", 700), ("L2", 280), ("L3", 20)),
         "remittance", "sender_id", "send_amt", "fx_spread", "status", (("DONE", 940), ("PENDING", 40), ("RETURNED", 16), ("BLOCKED", 4)),
         "corridor", (("US", 500), ("JP", 250), ("VN", 200), ("PH", 50)), "sent_at", "settled_at", "mtcn", "resend_of", 150_000, 2_400_000),
    Spec("pension", True, "participant", "emp_no", "plan_type", (("DC", 600), ("IRP", 380), ("DB", 20)),
         "contribution", "participant_id", "contrib_amt", "match_amt", "post_state", (("POSTED", 950), ("HELD", 30), ("REJECTED", 16), ("REVERSED", 4)),
         "source", (("EMPLOYER", 600), ("EMPLOYEE", 350), ("ROLLOVER", 50)), "received_at", "invested_at", "batch_ref", "reversal_of", 180_000, 2_000_000),
    Spec("voucher", True, "vendor", "vendor_no", "vendor_class", (("LOCAL", 880), ("OVERSEAS", 100), ("RELATED", 20)),
         "slip", "vendor_id", "slip_amt", "tax_amt", "approval", (("APPROVED", 920), ("DRAFT", 60), ("REJECTED", 16), ("VOID", 4)),
         "dept", (("SALES", 500), ("OPS", 300), ("HR", 150), ("LEGAL", 50)), "entered_at", "approved_at", "invoice_ref", "correction_of", 80_000, 2_100_000),
    Spec("parking", False, "car", "plate_no", "car_type", (("SEDAN", 700), ("SUV", 280), ("TRUCK", 20)),
         "stay", "car_id", "fee_amt", "discount", "pay_status", (("PAID", 940), ("OPEN", 40), ("WAIVED", 16), ("DISPUTE", 4)),
         "gate", (("A", 500), ("B", 300), ("C", 200)), "entered_at", "exited_at", "ticket_no", "merged_into", 250_000, 2_000_000),
    Spec("factory", False, "machine", "asset_no", "line", (("PRESS", 600), ("PAINT", 380), ("CLEAN", 20)),
         "job", "machine_id", "qty", "scrap_qty", "job_state", (("DONE", 930), ("QUEUED", 50), ("FAILED", 16), ("ABORTED", 4)),
         "shift", (("DAY", 500), ("SWING", 300), ("NIGHT", 200)), "started_at", "ended_at", "lot_no", "rework_of", 5_000, 2_200_000),
    Spec("ads", False, "campaign", "campaign_key", "objective", (("REACH", 600), ("CLICK", 380), ("LEAD", 20)),
         "click", "campaign_id", "cost", "bid", "quality", (("VALID", 950), ("SUSPECT", 30), ("BOT", 16), ("TEST", 4)),
         "device", (("MOBILE", 700), ("DESKTOP", 250), ("TV", 50)), "clicked_at", "converted_at", "request_id", "dup_of", 20_000, 2_500_000),
    Spec("gym", False, "athlete", "card_key", "membership", (("MONTHLY", 700), ("YEARLY", 280), ("STAFF", 20)),
         "checkin", "athlete_id", "kcal", "minutes_over", "entry_result", (("OK", 950), ("LATE", 30), ("DENIED", 16), ("FORCED", 4)),
         "zone", (("WEIGHT", 500), ("CARDIO", 350), ("POOL", 150)), "entered_at", "left_at", "device_seq", "retry_of", 100_000, 1_900_000),
)


def schema(s: Spec):
    ref = f"CONCAT('R', LPAD(n - IF(n % 50 = 0, 1, 0), 14, '0'))"
    return (
        table(s.parent, s.parents, [
            (s.code, "VARCHAR(12)", "CONCAT('K', LPAD(n, 9, '0'))"),
            ("pname", "VARCHAR(40)", f"CONCAT({word(s.name[:3] + 'w')}, '-', n)"),
            (s.grp, "VARCHAR(10)", pick(s.name[:3] + "g", *s.grps)),
            ("joined_on", "DATE", day(s.parents, "2015-01-01", 3600)),
            ("closed_at", "DATETIME NULL", nullable(s.name[:3] + "c", 40, at(s.parents, "2024-01-01", 700))),
        ], [f"UNIQUE KEY uk_{s.parent}_{s.code} ({s.code})"])
        + table(s.fact, s.facts, [
            (s.fk, "BIGINT", skew(s.name[:3] + "f", s.parents, 2)),
            (s.amount, "DECIMAL(18,2)", money(s.name[:3] + "a", 100000, 4)),
            (s.extra, "DECIMAL(18,2) NULL", nullable(s.name[:3] + "e", 120, money(s.name[:3] + "ev", 5000))),
            (s.state, "VARCHAR(10)", pick(s.name[:3] + "s", *s.states)),
            (s.chan, "VARCHAR(10)", pick(s.name[:3] + "h", *s.chans)),
            (s.at, "DATETIME(3)", ms(s.facts)),
            (s.done, "DATETIME NULL", nullable(s.name[:3] + "d", 90, at(s.facts, "2024-01-01", 730))),
            (s.ref, "VARCHAR(24)", ref),
            (s.link, "BIGINT NULL", nullable(s.name[:3] + "l", 4, uni(s.name[:3] + "li", s.facts))),
            ("memo", "VARCHAR(100) NULL", nullable(s.name[:3] + "m", 300, f"CONCAT({word(s.name[:3] + 'mm')}, ' memo ', n % 500)")),
            ("score", "INT", rnd(s.name[:3] + "sc", 1000)),
        ], [f"KEY idx_{s.fact}_parent ({s.fk}, {s.at})", f"KEY idx_{s.fact}_at ({s.at})", f"KEY idx_{s.fact}_ref ({s.ref})"])
    )


HOLDOUT5 = {s.name: schema(s) for s in SPECS}
