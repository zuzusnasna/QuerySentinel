"""세 번째 봉인 세트의 도메인: hr(인사·근태), telco(통신 요금), delivery(배달), game(게임). 규칙을 고치는 쪽은 열지 않는다."""
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def day(rows, start="2024-01-01", days=730):
    return f"DATE({at(rows, start, days)})"


def month(expr):
    return f"DATE_FORMAT({expr}, '%Y-%m')"


HR = (
    table("departments", 500, [
        ("parent_id", "BIGINT NULL", "IF(n <= 20, NULL, 1 + n % 20)"),
        ("title", "VARCHAR(40)", "CONCAT('dept-', n)"),
        ("site", "VARCHAR(10)", pick("ds", ("SEOUL", 600), ("BUSAN", 250), ("DAEJEON", 150))),
    ])
    + table("employees", 300_000, [
        ("dept_id", "BIGINT", skew("ed", 500, 2)),
        ("manager_id", "BIGINT NULL", "IF(n <= 100, NULL, 1 + n % 5000)"),
        ("emp_no", "VARCHAR(12)", "CONCAT('E', LPAD(n, 7, '0'))"),
        ("email", "VARCHAR(80)", "CONCAT('emp',n,'@firm.example')"),
        ("last_name", "VARCHAR(20)", f"CONCAT('ln', {rnd('el', 2000)})"),
        ("state", "VARCHAR(10)", pick("es", ("WORKING", 850), ("ON_LEAVE", 30), ("RETIRED", 120))),
        ("salary", "INT", f"{skew('sa', 9000, 3)} * 10000"),
        ("hired_on", "DATE", day(300_000, "2010-01-01", 5800)),
        ("left_on", "DATE NULL", nullable("lf", 120, day(300_000, "2020-01-01", 2100))),
    ])
    + table("attendance", 3_000_000, [
        ("emp_id", "BIGINT", uni("ae", 300000)),
        ("work_date", "DATE", day(3_000_000)),
        ("clock_in", "DATETIME", at(3_000_000)),
        ("clock_out", "DATETIME NULL", nullable("co", 995, at(3_000_000) + f" + INTERVAL {rnd('cm', 700)} MINUTE")),
        ("kind", "VARCHAR(8)", pick("ak", ("OFFICE", 700), ("REMOTE", 270), ("TRIP", 25), ("NIGHT", 5))),
    ])
    + table("payslips", 2_000_000, [
        ("emp_id", "BIGINT", "1 + (n - 1) % 300000"),
        ("pay_month", "CHAR(7)", month(at(2_000_000))),
        ("net", "INT", f"{uni('pn', 900)} * 10000"),
        ("paid_at", "DATETIME NULL", nullable("pp", 990, at(2_000_000, "2024-01-25"))),
    ])
    + table("leave_requests", 800_000, [
        ("emp_id", "BIGINT", skew("le", 300000, 2)),
        ("approver_id", "BIGINT", uni("lap", 5000)),
        ("leave_type", "VARCHAR(8)", pick("lt", ("ANNUAL", 800), ("SICK", 150), ("PARENTAL", 10), ("UNPAID", 40))),
        ("state", "VARCHAR(10)", pick("ls", ("APPROVED", 920), ("REJECTED", 60), ("PENDING", 20))),
        ("start_on", "DATE", day(800_000)),
        ("days", "INT", uni("ld", 10)),
        ("requested_at", "DATETIME", at(800_000, "2023-12-01")),
    ])
)

TELCO = (
    table("plans", 200, [
        ("plan_name", "VARCHAR(30)", "CONCAT('plan-', n)"),
        ("monthly_fee", "INT", f"{uni('pf', 100)} * 1000"),
    ])
    + table("subscribers", 400_000, [
        ("msisdn", "VARCHAR(16)", "CONCAT('010', LPAD(n * 61 % 100000000, 8, '0'))"),
        ("plan_id", "BIGINT", skew("sp", 200, 2)),
        ("state", "VARCHAR(10)", pick("ss", ("ACTIVE", 900), ("PAUSED", 30), ("CLOSED", 69), ("BLOCKED", 1))),
        ("region", "VARCHAR(8)", f"CONCAT('R', LPAD({uni('sr', 250)}, 3, '0'))"),
        ("activated_at", "DATETIME", at(400_000, "2018-01-01", 2900)),
    ])
    + table("calls", 3_000_000, [
        ("subscriber_id", "BIGINT", skew("cs", 400000, 2)),
        ("callee", "VARCHAR(16)", f"CONCAT('010', LPAD({uni('cc', 400000)} * 61 % 100000000, 8, '0'))"),
        ("kind", "VARCHAR(6)", pick("ck", ("VOICE", 700), ("VIDEO", 80), ("SMS", 217), ("INTL", 3))),
        ("duration_sec", "INT", skew("cd", 3600, 4)),
        ("cell_id", "INT", uni("ce", 20000)),
        ("started_at", "DATETIME", at(3_000_000)),
    ], ["KEY idx_calls_subscriber (subscriber_id)"])
    + table("bills", 2_400_000, [
        ("subscriber_id", "BIGINT", "1 + (n - 1) % 400000"),
        ("bill_month", "CHAR(7)", month(at(2_400_000, "2025-07-01", 180))),
        ("amount", "INT", f"{skew('ba', 2000, 3)} * 100"),
        ("due_on", "DATE", day(2_400_000, "2025-07-25", 180)),
        ("paid_at", "DATETIME NULL", nullable("bp", 975, at(2_400_000, "2025-07-20", 180))),
    ])
    + table("data_usage", 2_500_000, [
        ("subscriber_id", "BIGINT", uni("du", 400000)),
        ("used_mb", "INT", skew("dm", 50000, 5)),
        ("used_on", "DATE", day(2_500_000, "2025-01-01", 365)),
        ("network", "VARCHAR(4)", pick("dn", ("5G", 600), ("LTE", 398), ("3G", 2))),
    ])
)

DELIVERY = (
    table("stores", 40_000, [
        ("area_code", "VARCHAR(8)", f"CONCAT('A', LPAD({uni('sa1', 400)}, 4, '0'))"),
        ("category", "VARCHAR(10)", pick("sc", ("KOREAN", 350), ("CHICKEN", 250), ("PIZZA", 150), ("CAFE", 200), ("VEGAN", 50))),
        ("store_name", "VARCHAR(60)", f"CONCAT({word('sn1')}, ' ', {word('sn2')}, ' kitchen ', n)"),
        ("is_open", "INT", f"IF({rnd('so', 100)} < 80, 1, 0)"),
        ("rating", "DECIMAL(3,2)", f"3 + {rnd('sr1', 200)} / 100"),
        ("min_amount", "INT", f"{uni('smn', 30)} * 1000"),
    ])
    + table("food_orders", 2_000_000, [
        ("store_id", "BIGINT", skew("fs", 40000, 2)),
        ("user_id", "BIGINT", skew("fu", 500000, 2)),
        ("rider_id", "BIGINT NULL", nullable("fr", 970, uni("frv", 30000))),
        ("status", "VARCHAR(10)", pick("fst", ("DONE", 930), ("CANCELED", 55), ("COOKING", 10), ("WAITING", 5))),
        ("pay_key", "VARCHAR(32)", "MD5(CONCAT('pay', n))"),
        ("amount", "INT", f"{skew('fa', 1000, 3)} * 100"),
        ("tip", "INT", f"{rnd('ft', 20)} * 500"),
        ("ordered_at", "DATETIME", at(2_000_000)),
        ("delivered_at", "DATETIME NULL", nullable("fd", 930, at(2_000_000) + f" + INTERVAL {rnd('fdm', 90)} MINUTE")),
    ], ["KEY idx_food_orders_store (store_id)"])
    + table("order_menus", 3_000_000, [
        ("order_id", "BIGINT", "1 + (n - 1) * 2 DIV 3"),
        ("menu_id", "BIGINT", skew("om", 200000, 2)),
        ("qty", "INT", uni("oq", 4)),
        ("price", "INT", f"{uni('op', 300)} * 100"),
    ])
    + table("coupons", 1_200_000, [
        ("user_id", "BIGINT", skew("cu", 500000, 2)),
        ("code", "VARCHAR(20)", "CONCAT('C-', UPPER(LEFT(MD5(CONCAT('cp', n)), 12)))"),
        ("campaign", "VARCHAR(16)", f"CONCAT('camp', {skew('cc1', 300, 2)})"),
        ("discount", "INT", f"{uni('cd1', 20)} * 500"),
        ("used_at", "DATETIME NULL", nullable("cus", 600, at(1_200_000, "2024-01-05"))),
        ("expires_at", "DATETIME", at(1_200_000, "2024-03-01")),
    ])
)

GAME = (
    table("guilds", 5000, [
        ("guild_name", "VARCHAR(30)", "CONCAT('guild', n)"),
        ("country", "VARCHAR(4)", pick("gc", ("KR", 600), ("US", 250), ("TW", 150))),
    ])
    + table("players", 300_000, [
        ("nickname", "VARCHAR(30)", f"CONCAT({word('pn1')}, '_', n)"),
        ("guild_id", "BIGINT NULL", nullable("pg", 600, skew("pgv", 5000, 2))),
        ("lvl", "INT", skew("pl", 100, 2)),
        ("gold", "BIGINT", f"{skew('pgo', 100000, 5)} * 10"),
        ("country", "VARCHAR(4)", pick("pc", ("KR", 700), ("US", 200), ("TW", 97), ("BR", 3))),
        ("banned_at", "DATETIME NULL", nullable("pb", 4, at(300_000, "2025-01-01", 365))),
        ("last_login_at", "DATETIME", at(300_000, "2025-01-01", 365)),
    ])
    + table("match_players", 3_000_000, [
        ("match_id", "BIGINT", "1 + (n - 1) DIV 6"),
        ("player_id", "BIGINT", skew("mp", 300000, 2)),
        ("score", "INT", skew("ms", 10000, 3)),
        ("kills", "INT", skew("mk", 30, 3)),
        ("outcome", "VARCHAR(6)", pick("mo", ("WIN", 490), ("LOSE", 500), ("LEFT", 10))),
        ("played_at", "DATETIME", at(3_000_000)),
    ])
    + table("owned_items", 2_000_000, [
        ("player_id", "BIGINT", skew("oi", 300000, 2)),
        ("item_id", "BIGINT", skew("oii", 5000, 2)),
        ("grade", "INT", pick("og", (1, 700), (2, 220), (3, 70), (4, 9), (5, 1))),
        ("equipped", "INT", f"IF({rnd('oe', 100)} < 8, 1, 0)"),
        ("acquired_at", "DATETIME", at(2_000_000)),
    ])
    + table("mails", 1_500_000, [
        ("player_id", "BIGINT", skew("ml", 300000, 2)),
        ("sender", "VARCHAR(10)", pick("mls", ("SYSTEM", 600), ("GUILD", 250), ("FRIEND", 145), ("GM", 5))),
        ("subject", "VARCHAR(100)", f"CONCAT({word('mj')}, ' reward ', n % 5000)"),
        ("read_at", "DATETIME NULL", nullable("mr1", 850, at(1_500_000, "2024-01-02"))),
        ("sent_at", "DATETIME", at(1_500_000)),
    ], ["KEY idx_mails_player (player_id)"])
)

HOLDOUT3 = {"hr": HR, "telco": TELCO, "delivery": DELIVERY, "game": GAME}
