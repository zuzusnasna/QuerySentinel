"""실측 문제가 쓰는 스키마와 데이터. 난수 없이 MD5로 만들어 언제 다시 만들어도 같다. CRC32는 salt끼리 값이 얽혀 쓰지 않는다."""

SEQ = """DROP DATABASE IF EXISTS live_seq; CREATE DATABASE live_seq; USE live_seq;
CREATE TABLE d (n INT PRIMARY KEY); INSERT INTO d VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9);
CREATE TABLE seq (n INT PRIMARY KEY);
INSERT INTO seq SELECT a.n+10*b.n+100*c.n+1000*e.n+10000*f.n+100000*g.n+1 FROM d a,d b,d c,d e,d f,d g ORDER BY 1;"""


def h(salt, mod):
    """행 번호와 salt로 정한 0 이상 mod 미만의 값"""
    return f"(CONV(LEFT(MD5(CONCAT('{salt}',n)),12),16,10) % {mod})"


def pick(salt, *values):
    return f"ELT(1+{h(salt, len(values))}, {', '.join(repr(v) for v in values)})"


def fill(table, rows, **columns):
    return (f"INSERT INTO {table} ({', '.join(columns)}) SELECT {', '.join(columns.values())} "
            f"FROM live_seq.seq WHERE n <= {rows} ORDER BY n;")


def when(salt, days, start="2026-01-01"):
    return f"'{start}' + INTERVAL {h(salt, days * 86400)} SECOND"


SHOP = ["""CREATE TABLE customers (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, email VARCHAR(120) NOT NULL, name VARCHAR(60) NOT NULL, phone VARCHAR(20) NULL,
  country CHAR(2) NOT NULL, tier VARCHAR(10) NOT NULL, signup_at DATETIME NOT NULL, referrer_id BIGINT NULL,
  UNIQUE KEY uq_customers_email (email), KEY idx_customers_signup (signup_at));""",
        """CREATE TABLE products (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, sku VARCHAR(20) NOT NULL, name VARCHAR(100) NOT NULL, category_id INT NOT NULL,
  seller_id BIGINT NOT NULL, price DECIMAL(10,2) NOT NULL, stock INT NOT NULL, attrs JSON NOT NULL,
  brand VARCHAR(20) GENERATED ALWAYS AS (attrs->>'$.brand') VIRTUAL, discontinued_at DATETIME NULL,
  UNIQUE KEY uq_products_sku (sku), KEY idx_products_category (category_id));""",
        """CREATE TABLE orders (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, order_no VARCHAR(20) NOT NULL, customer_id BIGINT NOT NULL, status VARCHAR(12) NOT NULL,
  total DECIMAL(10,2) NOT NULL, coupon_code VARCHAR(20) NULL, memo VARCHAR(200) NOT NULL, created_at DATETIME NOT NULL, shipped_at DATETIME NULL,
  UNIQUE KEY uq_orders_no (order_no), KEY idx_orders_customer (customer_id), KEY idx_orders_created (created_at));""",
        """CREATE TABLE order_items (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, order_id BIGINT NOT NULL, product_id BIGINT NOT NULL, qty INT NOT NULL,
  unit_price DECIMAL(10,2) NOT NULL, KEY idx_items_order (order_id));""",
        """CREATE TABLE reviews (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, product_id BIGINT NOT NULL, customer_id BIGINT NOT NULL, rating TINYINT NOT NULL,
  body TEXT NOT NULL, helpful INT NOT NULL, created_at DATETIME NOT NULL,
  KEY idx_reviews_product (product_id));""",
        """CREATE TABLE shipments (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, order_ref BIGINT NOT NULL, carrier VARCHAR(10) NOT NULL, tracking_no VARCHAR(24) NOT NULL,
  status VARCHAR(12) NOT NULL, promised_on DATE NOT NULL, delivered_at DATETIME NULL,
  UNIQUE KEY uq_shipments_tracking (tracking_no), KEY idx_shipments_promised (promised_on));""",
        fill("customers", 60000, email="CONCAT('user',n,'@mail.test')", name="CONCAT('Customer ',n)",
             phone=f"IF({h('ph', 10)}=0, NULL, CONCAT('010-',LPAD({h('p1', 100)},4,'0'),'-',LPAD({h('p3', 2000)},4,'0')))",
             country=f"IF({h('co', 400)}=0,'IS',{pick('c2', 'KR', 'US', 'JP', 'DE', 'FR')})",
             tier=f"IF({h('ti', 50)}=0,'vip',{pick('t2', 'basic', 'plus')})", signup_at=when("su", 700, "2025-01-01"),
             referrer_id=f"IF({h('rf', 3)}=0, NULL, 1+{h('r2', 60000)})"),
        fill("products", 40000, sku="CONCAT(" + pick("sk", "BAG", "CAP", "TOY", "MUG", "PEN", "LMP", "RUG", "BED", "JAR", "KIT") + ",'-',LPAD(n,6,'0'))",
             name="CONCAT('Product ',n)", category_id=f"1+{h('ca', 40)}", seller_id=f"1+{h('se', 900)}",
             price=f"1+{h('pr', 90000)}/100", stock=h("st", 500),
             attrs=f"JSON_OBJECT('brand', CONCAT('b',{h('br', 400)}), 'color', {pick('cl', 'red', 'blue', 'black', 'white')}, 'weight', {h('we', 5000)})",
             discontinued_at=f"IF({h('di', 20)}=0, {when('d2', 300)}, NULL)"),
        fill("orders", 200000, order_no="CAST(500000+n AS CHAR)",
             customer_id=f"IF({h('cx', 100)}<6, 77, 1+{h('cu', 60000)})",
             status=f"IF({h('sx', 500)}=0,'hold',{pick('s2', 'paid', 'paid', 'paid', 'shipped', 'shipped', 'cancelled')})",
             total=f"5+{h('to', 90000)}/100", coupon_code=f"IF({h('cc', 40)}=0, CONCAT('C',{h('c3', 300)}), NULL)",
             memo="REPEAT('gift note ', 1 + n % 12)", created_at="'2026-01-01' + INTERVAL n*150 SECOND",
             shipped_at=f"IF({h('sh', 5)}=0, NULL, '2026-01-01' + INTERVAL n*150 + {h('s3', 400000)} SECOND)"),
        fill("order_items", 400000, order_id=f"1+{h('oi', 200000)}", product_id=f"1+{h('op', 38000)}", qty=f"1+{h('q', 5)}",
             unit_price=f"1+{h('up', 90000)}/100"),
        fill("reviews", 120000, product_id=f"IF({h('rx', 100)}<8, 501, 1+{h('rp', 40000)})", customer_id=f"1+{h('rc', 60000)}",
             rating=f"1+{h('ra', 5)}", body="REPEAT('good item ', 5 + n % 20)", helpful=h("he", 300), created_at=when("cr", 350)),
        fill("shipments", 150000, order_ref=f"500001+{h('or', 200000)}", carrier=pick("cr", "DHL", "UPS", "CJ", "HANJIN"),
             tracking_no="CONCAT('T',LPAD(n,9,'0'))", status=pick("s4", "moving", "done", "done", "done"),
             promised_on=f"DATE({when('po', 350)})", delivered_at=f"IF({h('dl', 4)}=0, NULL, {when('d5', 350)})")]

FLEET = ["""CREATE TABLE vehicles (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, plate VARCHAR(12) NOT NULL, depot_id INT NOT NULL, model VARCHAR(20) NOT NULL,
  active TINYINT NOT NULL, commissioned_on DATE NOT NULL, UNIQUE KEY uq_vehicles_plate (plate), KEY idx_vehicles_depot (depot_id));""",
         """CREATE TABLE drivers (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(60) NOT NULL, license_no VARCHAR(20) NOT NULL, team_id INT NOT NULL,
  hired_on DATE NOT NULL, KEY idx_drivers_hired (hired_on));""",
         """CREATE TABLE trips (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, vehicle_id BIGINT NOT NULL, driver_id BIGINT NOT NULL, parent_trip_id BIGINT NULL, started_at DATETIME NOT NULL,
  ended_at DATETIME NULL, distance_km DECIMAL(8,2) NOT NULL, status VARCHAR(10) NOT NULL, route_code VARCHAR(16) NOT NULL, remark VARCHAR(200) NOT NULL,
  KEY idx_trips_vehicle (vehicle_id), KEY idx_trips_driver_started (driver_id, started_at), KEY idx_trips_route (route_code));""",
         """CREATE TABLE pings (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, vehicle_id BIGINT NOT NULL, recorded_at DATETIME NOT NULL, speed SMALLINT NOT NULL,
  fuel_pct TINYINT NOT NULL, event_type VARCHAR(12) NOT NULL, meta JSON NOT NULL,
  firmware VARCHAR(12) GENERATED ALWAYS AS (meta->>'$.fw') VIRTUAL, KEY idx_pings_recorded (recorded_at));""",
         """CREATE TABLE service_logs (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, vehicle_id BIGINT NOT NULL, kind VARCHAR(16) NOT NULL, cost DECIMAL(10,2) NOT NULL,
  serviced_on DATE NOT NULL, next_due_on DATE NULL, note TEXT NOT NULL, KEY idx_service_due (next_due_on), KEY idx_service_kind (kind));""",
         fill("vehicles", 5000, plate="CONCAT(" + pick("pl", "SEL", "PUS", "ICN", "DGU") + ",'-',LPAD(n,5,'0'))", depot_id=f"1+{h('de', 50)}",
              model=pick("mo", "van-s", "van-l", "truck-m", "truck-h"), active=f"IF({h('ac', 10)}=0,0,1)", commissioned_on=f"DATE({when('cm', 1500, '2021-01-01')})"),
         fill("drivers", 8000, name="CONCAT('Driver ',n)", license_no="CONCAT('L',LPAD(n,8,'0'))", team_id=f"1+{h('te', 200)}",
              hired_on=f"DATE({when('hi', 3000, '2018-01-01')})"),
         fill("trips", 200000, vehicle_id=f"1+{h('ve', 4800)}", driver_id=f"1+{h('dr', 7500)}",
              parent_trip_id=f"IF(n<100 OR {h('pt', 4)}>0, NULL, 1+{h('p2', 200000)})", started_at="'2026-01-01' + INTERVAL n*150 SECOND",
              ended_at=f"IF({h('en', 200)}=0, NULL, '2026-01-01' + INTERVAL n*150 + 600 + {h('e2', 20000)} SECOND)", distance_km=f"{h('dk', 100000)}/100",
              status=f"IF({h('sq', 400)}=0,'aborted',{pick('ts', 'done', 'done', 'done', 'late')})", route_code=f"CONCAT({pick('rt', 'NORTH', 'SOUTH', 'WEST', 'EAST')},'-',LPAD({h('r3', 900)},4,'0'))",
              remark="REPEAT('road note ', 1 + n % 12)"),
         fill("pings", 400000, vehicle_id=f"1+{h('pv', 5000)}", recorded_at="'2026-06-01' + INTERVAL n*40 SECOND", speed=h("sp", 130), fuel_pct=h("fu", 101),
              event_type=f"IF({h('ev', 800)}=0,'crash',{pick('e3', 'move', 'move', 'move', 'stop', 'idle')})",
              meta=f"JSON_OBJECT('fw', CONCAT('v',{h('fw', 250)}), 'sat', {h('sa', 20)}, 'src', {pick('sr', 'gps', 'gps', 'cell')})"),
         fill("service_logs", 100000, vehicle_id=f"1+{h('sv', 5000)}", kind=pick("ki", "tire", "oil", "brake", "battery", "wash"),
              cost=f"10+{h('cs', 90000)}/100", serviced_on=f"DATE({when('so', 700, '2025-01-01')})",
              next_due_on=f"IF({h('nd', 3)}=0, NULL, DATE({when('n2', 700, '2025-06-01')}))", note="REPEAT('checked parts ', 5 + n % 20)")]

DESK = ["""CREATE TABLE workspaces (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, slug VARCHAR(40) NOT NULL, plan VARCHAR(10) NOT NULL, created_at DATETIME NOT NULL,
  UNIQUE KEY uq_workspaces_slug (slug));""",
        """CREATE TABLE members (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, workspace_id BIGINT NOT NULL, email VARCHAR(120) NOT NULL, role VARCHAR(10) NOT NULL,
  last_seen_at DATETIME NULL, deleted_at DATETIME NULL, bio VARCHAR(300) NOT NULL, KEY idx_members_workspace (workspace_id), KEY idx_members_email (email));""",
        """CREATE TABLE tickets (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, workspace_id BIGINT NOT NULL, requester_id BIGINT NOT NULL, assignee_id BIGINT NULL, parent_id BIGINT NULL,
  subject VARCHAR(160) NOT NULL, state VARCHAR(10) NOT NULL, priority TINYINT NOT NULL, opened_at DATETIME NOT NULL, closed_at DATETIME NULL,
  KEY idx_tickets_workspace_state (workspace_id, state), KEY idx_tickets_opened (opened_at));""",
        """CREATE TABLE ticket_events (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, ticket_id BIGINT NOT NULL, actor_id BIGINT NOT NULL, kind VARCHAR(12) NOT NULL,
  created_at DATETIME NOT NULL, payload JSON NOT NULL, KEY idx_events_actor (actor_id));""",
        """CREATE TABLE invoices (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, workspace_id BIGINT NOT NULL, invoice_no VARCHAR(16) NOT NULL, amount DECIMAL(10,2) NOT NULL,
  issued_on DATE NOT NULL, paid_at DATETIME NULL, status VARCHAR(10) NOT NULL, memo VARCHAR(200) NOT NULL,
  UNIQUE KEY uq_invoices_no (invoice_no), KEY idx_invoices_workspace_issued (workspace_id, issued_on), KEY idx_invoices_issued (issued_on));""",
        """CREATE TABLE articles (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, workspace_id BIGINT NOT NULL, title VARCHAR(160) NOT NULL, body TEXT NOT NULL, views INT NOT NULL,
  lang CHAR(2) NOT NULL, published_at DATETIME NOT NULL, KEY idx_articles_published (published_at), KEY idx_articles_workspace (workspace_id));""",
        fill("workspaces", 2000, slug="CONCAT('team-',LPAD(n,5,'0'))", plan=f"IF({h('pn', 100)}=0,'enterprise',{pick('p5', 'free', 'pro')})", created_at=when("wc", 900, "2024-01-01")),
        fill("members", 50000, workspace_id=f"IF({h('mx', 100)}<16, 12, 1+{h('mw', 2000)})", email="CONCAT('Member',n,'@corp.test')",
             role=pick("ro", "agent", "agent", "admin", "guest"), last_seen_at=f"IF({h('ls', 8)}=0, NULL, {when('l2', 350)})",
             deleted_at=f"IF({h('dd', 5)}=0, {when('d6', 350)}, NULL)", bio="REPEAT('about me ', 1 + n % 25)"),
        fill("tickets", 200000, workspace_id=f"IF({h('tx', 100)}<8, 12, 1+{h('tw', 2000)})", requester_id=f"1+{h('tr', 50000)}",
             assignee_id=f"IF({h('ta', 6)}=0, NULL, 1+{h('t3', 50000)})", parent_id=f"IF(n<100 OR {h('tp', 5)}>0, NULL, 1+{h('t4', 200000)})",
             subject="CONCAT('Ticket about ', " + pick("sb", "login", "billing", "export", "sync", "crash") + ", ' number ', n)",
             state=pick("tt", "open", "closed", "closed", "closed", "waiting"), priority=f"1+{h('py', 5)}", opened_at="'2026-01-01' + INTERVAL n*150 SECOND",
             closed_at=f"IF({h('tc', 3)}=0, NULL, '2026-01-01' + INTERVAL n*150 + {h('t5', 900000)} SECOND)"),
        fill("ticket_events", 400000, ticket_id=f"1+{h('et', 200000)}", actor_id=f"1+{h('ea', 50000)}", kind=f"IF({h('ek', 300)}=0,'escalate',{pick('e4', 'comment', 'comment', 'assign', 'close')})",
             created_at="'2026-01-01' + INTERVAL n*75 SECOND", payload=f"JSON_OBJECT('source', {pick('es', 'api', 'web', 'mail')}, 'size', {h('ez', 5000)})"),
        fill("invoices", 120000, workspace_id=f"1+{h('iw', 2000)}", invoice_no="CONCAT('INV',LPAD(n,8,'0'))", amount=f"10+{h('ia', 500000)}/100",
             issued_on=f"DATE({when('ii', 700, '2025-01-01')})", paid_at=f"IF({h('ip', 12)}=0, NULL, {when('i2', 350)})",
             status=f"IF({h('is', 300)}=0,'disputed',{pick('i3', 'paid', 'paid', 'paid', 'due')})", memo="REPEAT('invoice memo ', 1 + n % 10)"),
        fill("articles", 60000, workspace_id=f"1+{h('aw', 2000)}", title="CONCAT('Guide ', n)", body="REPEAT('help text ', 20 + n % 40)", views=h("av", 100000),
             lang=pick("al", "ko", "en", "en", "ja"), published_at=when("ap", 700, "2025-01-01"))]

CLINIC = ["""CREATE TABLE patients (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, chart_no VARCHAR(16) CHARACTER SET utf8mb3 NOT NULL, name VARCHAR(60) NOT NULL, birth_on DATE NOT NULL,
  region VARCHAR(10) NOT NULL, phone VARCHAR(20) NOT NULL, UNIQUE KEY uq_patients_chart (chart_no), KEY idx_patients_birth (birth_on));""",
          """CREATE TABLE doctors (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, staff_no VARCHAR(12) NOT NULL, name VARCHAR(60) NOT NULL, dept VARCHAR(20) NOT NULL,
  UNIQUE KEY uq_doctors_staff (staff_no));""",
          """CREATE TABLE visits (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, patient_id BIGINT NOT NULL, doctor_id BIGINT NOT NULL, dept VARCHAR(20) NOT NULL, visited_at DATETIME NOT NULL,
  fee DECIMAL(10,2) NOT NULL, outcome VARCHAR(12) NOT NULL, referred_from BIGINT NULL, note VARCHAR(300) NOT NULL,
  KEY idx_visits_patient (patient_id), KEY idx_visits_visited_doctor (visited_at, doctor_id), KEY idx_visits_doctor (doctor_id));""",
          """CREATE TABLE prescriptions (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, visit_id BIGINT NOT NULL, drug_code VARCHAR(12) NOT NULL, dose SMALLINT NOT NULL, days SMALLINT NOT NULL,
  issued_at DATETIME NOT NULL, KEY idx_prescriptions_drug (drug_code));""",
          """CREATE TABLE lab_results (
  id BIGINT PRIMARY KEY AUTO_INCREMENT, chart_no VARCHAR(16) NOT NULL, staff_no BIGINT NOT NULL, test_code VARCHAR(10) NOT NULL, value DECIMAL(8,2) NOT NULL,
  flagged TINYINT NOT NULL, taken_at DATETIME NOT NULL, raw JSON NOT NULL, KEY idx_labs_taken (taken_at));""",
          fill("patients", 60000, chart_no="CONCAT('P',LPAD(n,7,'0'))", name="CONCAT('Patient ',n)", birth_on=f"DATE({when('bi', 30000, '1940-01-01')})",
               region=pick("rg", "seoul", "busan", "daegu", "jeju", "ulsan"), phone=f"CONCAT('010-',LPAD({h('pp', 100)},4,'0'),'-',LPAD({h('p4', 2000)},4,'0'))"),
          fill("doctors", 500, staff_no="CAST(7000+n AS CHAR)", name="CONCAT('Doctor ',n)", dept=pick("dp", "cardio", "derma", "ortho", "neuro", "peds")),
          fill("visits", 250000, patient_id=f"1+{h('vp', 58000)}", doctor_id=f"1+{h('vd', 480)}", dept=pick("dv", "cardio", "derma", "ortho", "neuro", "peds"),
               visited_at="'2025-01-01' + INTERVAL n*240 SECOND", fee=f"10+{h('vf', 50000)}/100",
               outcome=f"IF({h('vo', 400)}=0,'transfer',{pick('v2', 'home', 'home', 'home', 'admit')})", referred_from=f"IF({h('vr', 6)}>0, NULL, 1+{h('v3', 250000)})",
               note="REPEAT('visit note ', 1 + n % 20)"),
          fill("prescriptions", 300000, visit_id=f"1+{h('pi', 250000)}", drug_code=f"CONCAT('D',LPAD({h('pd', 600)},4,'0'))", dose=f"1+{h('do', 500)}", days=f"1+{h('dy', 90)}",
               issued_at=when("pq", 700, "2025-01-01")),
          fill("lab_results", 250000, chart_no=f"CONCAT('P',LPAD(1+{h('lc', 60000)},7,'0'))", staff_no=f"7001+{h('lf', 500)}", test_code=pick("lt", "HBA1C", "LDL", "WBC", "CRP", "TSH"),
               value=f"{h('lv', 100000)}/100", flagged=f"IF({h('lg', 250)}=0,1,0)", taken_at="'2025-01-01' + INTERVAL n*240 SECOND",
               raw=f"JSON_OBJECT('device', CONCAT('dev',{h('ld', 300)}), 'lot', {h('ll', 900)})")]

DOMAINS = {"shop": SHOP, "fleet": FLEET, "desk": DESK, "clinic": CLINIC}
