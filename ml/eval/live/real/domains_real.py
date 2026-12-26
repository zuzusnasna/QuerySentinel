"""실서비스 모양의 도메인 4개. 개발용 mall·forum, 봉인용 ride·saas. 데이터는 MD5로만 만들어 언제 만들어도 같다."""


def rnd(salt, m):
    """행마다 0..m-1. CRC32는 salt끼리 상관이 생겨 MD5를 쓴다."""
    return f"(CONV(LEFT(MD5(CONCAT('{salt}',n)),8),16,10) % {m})"


def skew(salt, top, power=3):
    """1..top. 작은 번호에 몰린다(power=3이면 앞 10%가 46%)."""
    return f"(1 + FLOOR(POW({rnd(salt, 1000000)}/1000000, {power}) * {top}))"


def uni(salt, top):
    return f"(1 + {rnd(salt, top)})"


def pick(salt, *weighted):
    """('A', 80), ('B', 20)처럼 백분율(1000분율)로 고른다."""
    total, out, r = sum(w for _, w in weighted), [], rnd(salt, sum(w for _, w in weighted))
    acc = 0
    for value, weight in weighted[:-1]:
        acc += weight
        out.append(f"WHEN {r} < {acc} THEN {value!r}")
    assert total
    return f"CASE {' '.join(out)} ELSE {weighted[-1][0]!r} END"


def at(rows, start="2024-01-01", days=730):
    """id가 클수록 나중 시각"""
    return f"(TIMESTAMP '{start} 00:00:00' + INTERVAL FLOOR(n * {days * 86400} / {rows}) SECOND)"


def nullable(salt, per1000, expr):
    return f"IF({rnd(salt, 1000)} < {per1000}, {expr}, NULL)"


def table(name, rows, columns, keys=()):
    cols = ", ".join(f"{c} {t}" for c, t, _ in columns)
    create = f"CREATE TABLE {name} (id BIGINT PRIMARY KEY, {cols}" + "".join(f", {k}" for k in keys) + ")"
    if rows <= 1_000_000:
        source = f"(SELECT n FROM live_seq.seq WHERE n <= {rows}) g"
    else:
        source = f"(SELECT s.n + 1000000 * d.n AS n FROM live_seq.seq s, live_seq.d d WHERE d.n <= {(rows - 1) // 1_000_000} AND s.n + 1000000 * d.n <= {rows}) g"
    insert = f"INSERT INTO {name} SELECT n, {', '.join(e for _, _, e in columns)} FROM {source} ORDER BY n"
    return [create, insert]


def word(salt):
    return f"ELT({uni(salt, 12)},'spring','summer','winter','classic','mini','pro','max','eco','smart','urban','basic','premium')"


MALL = (
    table("customers", 200_000, [
        ("email", "VARCHAR(80)", "CONCAT('user',n,'@example.com')"),
        ("name", "VARCHAR(40)", f"CONCAT('cust-', {rnd('cn', 50000)})"),
        ("phone", "VARCHAR(20)", "CONCAT('010', LPAD(n * 37 % 100000000, 8, '0'))"),
        ("grade", "VARCHAR(10)", pick("cg", ("BASIC", 900), ("SILVER", 70), ("GOLD", 25), ("VIP", 5))),
        ("created_at", "DATETIME", at(200_000)),
        ("deleted_at", "DATETIME NULL", nullable("cd", 30, at(200_000, "2025-01-01", 365))),
    ], ["UNIQUE KEY uk_customers_email (email)"])
    + table("categories", 200, [
        ("parent_id", "BIGINT NULL", "IF(n <= 10, NULL, 1 + n % 10)"),
        ("name", "VARCHAR(40)", "CONCAT('category-', n)"),
    ])
    + table("products", 50_000, [
        ("seller_id", "BIGINT", skew("ps", 2000)),
        ("category_id", "BIGINT", uni("pc", 200)),
        ("sku", "VARCHAR(20)", "CONCAT('SKU', LPAD(n, 8, '0'))"),
        ("name", "VARCHAR(80)", f"CONCAT({word('p1')}, ' ', {word('p2')}, ' item ', n)"),
        ("price", "DECIMAL(10,2)", f"{uni('pp', 2000)} * 100"),
        ("status", "VARCHAR(12)", pick("pst", ("ON_SALE", 850), ("SOLD_OUT", 100), ("HIDDEN", 50))),
        ("created_at", "DATETIME", at(50_000)),
        ("deleted_at", "DATETIME NULL", nullable("pd", 40, at(50_000, "2025-01-01", 365))),
    ], ["KEY idx_products_category (category_id)"])
    + table("orders", 1_000_000, [
        ("customer_id", "BIGINT", skew("oc", 200000)),
        ("order_no", "VARCHAR(24)", "CONCAT('ORD', LPAD(n, 10, '0'))"),
        ("status", "VARCHAR(12)", pick("os", ("COMPLETED", 850), ("CANCELLED", 80), ("PAID", 40), ("SHIPPED", 25), ("PENDING", 5))),
        ("channel", "VARCHAR(8)", pick("och", ("APP", 700), ("WEB", 280), ("PARTNER", 20))),
        ("total_amount", "DECIMAL(12,2)", f"{skew('ot', 5000, 4)} * 100"),
        ("coupon_code", "VARCHAR(16) NULL", nullable("ocp", 60, f"CONCAT('CPN', {uni('ocv', 300)})")),
        ("memo", "VARCHAR(200)", "REPEAT('memo ', 12)"),
        ("created_at", "DATETIME", at(1_000_000)),
        ("updated_at", "DATETIME", at(1_000_000, "2024-01-02")),
        ("deleted_at", "DATETIME NULL", nullable("od", 20, at(1_000_000, "2025-06-01", 180))),
    ], ["KEY idx_orders_customer (customer_id)"])
    + table("order_items", 2_500_000, [
        ("order_id", "BIGINT", "1 + (n - 1) * 2 DIV 5"),
        ("product_id", "BIGINT", skew("ip", 50000)),
        ("quantity", "INT", uni("iq", 5)),
        ("unit_price", "DECIMAL(10,2)", f"{uni('iu', 2000)} * 100"),
    ], ["KEY idx_order_items_order (order_id)"])
    + table("payments", 1_000_000, [
        ("order_id", "BIGINT", "n"),
        ("method", "VARCHAR(10)", pick("pm", ("CARD", 750), ("TRANSFER", 150), ("POINT", 80), ("VBANK", 20))),
        ("status", "VARCHAR(10)", pick("pms", ("DONE", 920), ("CANCELED", 65), ("FAILED", 13), ("READY", 2))),
        ("tid", "VARCHAR(32)", "MD5(CONCAT('tid', n))"),
        ("amount", "DECIMAL(12,2)", f"{skew('pa', 5000, 4)} * 100"),
        ("paid_at", "DATETIME", at(1_000_000)),
    ])
    + table("shipments", 900_000, [
        ("order_id", "BIGINT", "n"),
        ("tracking_no", "VARCHAR(20)", "CONCAT('', 600000000000 + n * 7)"),
        ("carrier", "VARCHAR(10)", pick("sc", ("CJ", 600), ("HANJIN", 250), ("POST", 150))),
        ("status", "VARCHAR(12)", pick("ss", ("DELIVERED", 965), ("IN_TRANSIT", 30), ("RETURNED", 5))),
        ("shipped_at", "DATETIME", at(900_000, "2024-01-03")),
    ])
)

FORUM = (
    table("users", 200_000, [
        ("login_id", "VARCHAR(30)", "CONCAT('member', n)"),
        ("nickname", "VARCHAR(30)", f"CONCAT('nick', {rnd('un', 100000)}, '_', n)"),
        ("status", "VARCHAR(10)", pick("us", ("NORMAL", 960), ("DORMANT", 35), ("BANNED", 5))),
        ("created_at", "DATETIME", at(200_000)),
    ], ["UNIQUE KEY uk_users_login (login_id)"])
    + table("boards", 100, [
        ("name", "VARCHAR(40)", "CONCAT('board-', n)"),
        ("visibility", "VARCHAR(8)", "IF(n % 10 = 0, 'PRIVATE', 'PUBLIC')"),
    ])
    + table("posts", 800_000, [
        ("board_id", "BIGINT", skew("pb", 100)),
        ("author_id", "BIGINT", skew("pa", 200000)),
        ("title", "VARCHAR(120)", f"CONCAT({word('t1')}, ' ', {word('t2')}, ' question ', n)"),
        ("body", "TEXT", "REPEAT('body text of the post. ', 20)"),
        ("status", "VARCHAR(10)", pick("pst", ("PUBLISHED", 930), ("DRAFT", 30), ("BLINDED", 40))),
        ("view_count", "INT", skew("pv", 100000, 6)),
        ("like_count", "INT", skew("pl", 2000, 8)),
        ("is_notice", "INT", f"IF({rnd('pn', 10000)} < 5, 1, 0)"),
        ("created_at", "DATETIME", at(800_000)),
        ("deleted_at", "DATETIME NULL", nullable("pdl", 50, at(800_000, "2025-01-01", 365))),
    ], ["KEY idx_posts_board (board_id)"])
    + table("comments", 2_000_000, [
        ("post_id", "BIGINT", skew("cp", 800000, 2)),
        ("author_id", "BIGINT", skew("ca", 200000)),
        ("parent_id", "BIGINT NULL", nullable("cpr", 200, uni("cpi", 2000000))),
        ("body", "VARCHAR(300)", "REPEAT('reply ', 20)"),
        ("created_at", "DATETIME", at(2_000_000)),
        ("deleted_at", "DATETIME NULL", nullable("cdl", 40, at(2_000_000, "2025-01-01", 365))),
    ], ["KEY idx_comments_post (post_id)"])
    + table("notifications", 2_000_000, [
        ("user_id", "BIGINT", skew("nu", 200000, 4)),
        ("type", "VARCHAR(12)", pick("nt", ("COMMENT", 500), ("LIKE", 400), ("MENTION", 80), ("SYSTEM", 20))),
        ("ref_id", "BIGINT", uni("nr", 800000)),
        ("message", "VARCHAR(160)", "REPEAT('notice ', 10)"),
        ("read_at", "DATETIME NULL", nullable("nrd", 940, at(2_000_000, "2024-01-02"))),
        ("created_at", "DATETIME", at(2_000_000)),
    ], ["KEY idx_notifications_user (user_id)"])
    + table("tags", 5000, [("name", "VARCHAR(30)", "CONCAT('tag', n)")], ["UNIQUE KEY uk_tags_name (name)"])
    + table("post_tags", 1_200_000, [
        ("post_id", "BIGINT", "1 + (n - 1) * 2 DIV 3"),
        ("tag_id", "BIGINT", skew("tt", 5000)),
    ], ["KEY idx_post_tags_post (post_id)"])
)

RIDE = (
    table("members", 200_000, [
        ("email", "VARCHAR(80)", "CONCAT('rider',n,'@example.com')"),
        ("phone", "VARCHAR(20)", "CONCAT('010', LPAD(n * 53 % 100000000, 8, '0'))"),
        ("name", "VARCHAR(40)", f"CONCAT('name-', {rnd('mn', 40000)})"),
        ("joined_at", "DATETIME", at(200_000)),
    ], ["UNIQUE KEY uk_members_email (email)"])
    + table("routes", 2000, [
        ("origin", "VARCHAR(20)", f"CONCAT('city', {uni('ro', 60)})"),
        ("destination", "VARCHAR(20)", f"CONCAT('city', {uni('rd', 60)})"),
        ("operator_id", "BIGINT", skew("rop", 80)),
    ])
    + table("vehicles", 3000, [
        ("plate_no", "VARCHAR(16)", "CONCAT('PL', LPAD(n, 6, '0'))"),
        ("operator_id", "BIGINT", skew("vop", 80)),
        ("status", "VARCHAR(10)", pick("vs", ("IN_SERVICE", 900), ("REPAIR", 70), ("RETIRED", 30))),
    ])
    + table("trips", 400_000, [
        ("route_id", "BIGINT", skew("tr", 2000, 2)),
        ("vehicle_id", "BIGINT", uni("tv", 3000)),
        ("departs_at", "DATETIME", at(400_000)),
        ("arrives_at", "DATETIME", at(400_000, "2024-01-01", 730) + " + INTERVAL 3 HOUR"),
        ("status", "VARCHAR(10)", pick("ts", ("ARRIVED", 940), ("CANCELED", 20), ("SCHEDULED", 40))),
        ("base_fare", "INT", f"{uni('tf', 80)} * 500"),
    ], ["KEY idx_trips_route (route_id)"])
    + table("reservations", 2_000_000, [
        ("member_id", "BIGINT", skew("vm", 200000)),
        ("trip_id", "BIGINT", "1 + (n - 1) DIV 5"),
        ("booking_code", "VARCHAR(12)", "UPPER(LEFT(MD5(CONCAT('bk', n)), 12))"),
        ("seat_no", "INT", "1 + (n - 1) % 5"),
        ("status", "VARCHAR(10)", pick("vst", ("USED", 840), ("CANCELED", 110), ("CONFIRMED", 45), ("HELD", 5))),
        ("price", "INT", f"{uni('vp', 80)} * 500"),
        ("reserved_at", "DATETIME", at(2_000_000, "2023-12-25")),
        ("canceled_at", "DATETIME NULL", nullable("vc", 110, at(2_000_000, "2023-12-28"))),
    ], ["KEY idx_reservations_trip (trip_id)"])
    + table("gps_logs", 3_000_000, [
        ("vehicle_id", "BIGINT", uni("gv", 3000)),
        ("trip_id", "BIGINT", "1 + (n - 1) * 2 DIV 15"),
        ("recorded_at", "DATETIME", at(3_000_000)),
        ("speed", "INT", skew("gs", 130, 2)),
        ("lat", "DECIMAL(9,6)", f"37 + {rnd('gla', 1000000)} / 1000000"),
        ("lng", "DECIMAL(9,6)", f"127 + {rnd('gln', 1000000)} / 1000000"),
    ])
    + table("refunds", 220_000, [
        ("reservation_id", "BIGINT", "n * 9"),
        ("reason", "VARCHAR(12)", pick("fr", ("CHANGE", 700), ("DELAY", 200), ("DUPLICATE", 90), ("FRAUD", 10))),
        ("amount", "INT", f"{uni('fa', 80)} * 500"),
        ("refunded_at", "DATETIME", at(220_000)),
    ])
)

SAAS = (
    table("tenants", 1000, [
        ("slug", "VARCHAR(30)", "CONCAT('org-', n)"),
        ("plan", "VARCHAR(10)", pick("tp", ("FREE", 600), ("TEAM", 300), ("ENTERPRISE", 100))),
    ], ["UNIQUE KEY uk_tenants_slug (slug)"])
    + table("accounts", 100_000, [
        ("tenant_id", "BIGINT", skew("at", 1000)),
        ("email", "VARCHAR(80)", "CONCAT('staff',n,'@corp.example')"),
        ("full_name", "VARCHAR(40)", f"CONCAT('person-', {rnd('an', 30000)})"),
        ("role", "VARCHAR(8)", pick("ar", ("MEMBER", 900), ("ADMIN", 80), ("OWNER", 20))),
        ("last_login_at", "DATETIME NULL", nullable("al", 800, at(100_000, "2025-01-01", 365))),
    ], ["KEY idx_accounts_tenant (tenant_id)"])
    + table("projects", 40_000, [
        ("tenant_id", "BIGINT", skew("pt", 1000)),
        ("code", "VARCHAR(16)", "CONCAT('PRJ-', n)"),
        ("name", "VARCHAR(60)", f"CONCAT({word('pn')}, ' project ', n)"),
        ("archived", "INT", f"IF({rnd('pa', 100)} < 30, 1, 0)"),
    ], ["KEY idx_projects_tenant (tenant_id)"])
    + table("tasks", 2_000_000, [
        ("tenant_id", "BIGINT", skew("kt", 1000)),
        ("project_id", "BIGINT", skew("kp", 40000, 2)),
        ("assignee_id", "BIGINT NULL", nullable("kan", 900, skew("ka", 100000, 2))),
        ("status", "VARCHAR(12)", pick("ks", ("DONE", 780), ("TODO", 130), ("IN_PROGRESS", 70), ("BLOCKED", 20))),
        ("priority", "INT", pick("kpr", (3, 600), (2, 300), (1, 90), (0, 10))),
        ("title", "VARCHAR(120)", f"CONCAT({word('k1')}, ' ', {word('k2')}, ' task ', n)"),
        ("description", "VARCHAR(400)", "REPEAT('detail ', 30)"),
        ("due_date", "DATE", f"DATE({at(2_000_000, '2024-02-01')} + INTERVAL {rnd('kd', 30)} DAY)"),
        ("created_at", "DATETIME", at(2_000_000)),
        ("deleted_at", "DATETIME NULL", nullable("kdl", 60, at(2_000_000, "2025-01-01", 365))),
    ], ["KEY idx_tasks_tenant (tenant_id)"])
    + table("audit_logs", 3_000_000, [
        ("tenant_id", "BIGINT", skew("lt", 1000)),
        ("account_id", "BIGINT", skew("la", 100000, 2)),
        ("action", "VARCHAR(10)", pick("lac", ("VIEW", 700), ("UPDATE", 200), ("CREATE", 80), ("DELETE", 19), ("EXPORT", 1))),
        ("target_type", "VARCHAR(8)", pick("ltt", ("TASK", 800), ("PROJECT", 150), ("ACCOUNT", 50))),
        ("target_id", "BIGINT", uni("lti", 2000000)),
        ("ip", "VARCHAR(20)", f"CONCAT('10.', {rnd('li1', 200)}, '.', {rnd('li2', 200)}, '.', {rnd('li3', 200)})"),
        ("created_at", "DATETIME", at(3_000_000)),
    ], ["KEY idx_audit_logs_tenant (tenant_id)"])
    + table("invoices", 300_000, [
        ("tenant_id", "BIGINT", skew("vt", 1000, 2)),
        ("invoice_no", "VARCHAR(20)", "CONCAT('INV-', LPAD(n, 8, '0'))"),
        ("status", "VARCHAR(8)", pick("vs", ("PAID", 940), ("VOID", 30), ("OPEN", 25), ("OVERDUE", 5))),
        ("amount", "DECIMAL(12,2)", f"{uni('va', 9000)} * 10"),
        ("issued_on", "DATE", f"DATE({at(300_000)})"),
    ])
)

DEV = {"mall": MALL, "forum": FORUM}
HOLDOUT = {"ride": RIDE, "saas": SAAS}
