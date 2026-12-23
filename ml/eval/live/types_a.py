"""실측 문제의 유형. 유형마다 도메인이 다른 두 문제가 있다.

(유형, 갈래, [(도메인, 쿼리, 정답안들, 대표 오답들), ...])
갈래: index(인덱스가 답), rewrite(재작성이 답), none(고칠 방법이 없음). 정답안과 오답은 verify_cases.py가 실제로 적용해 확인한다.
인덱스는 "테이블(컬럼, ...)"로 줄여 쓴다.
"""

INDEX = [
    ("sort-mixed-direction", [
        ("desk", "SELECT t.id, t.subject, t.priority, t.opened_at FROM tickets t WHERE t.workspace_id = 12 ORDER BY t.priority ASC, t.opened_at DESC LIMIT 20",
         ["tickets(workspace_id, priority, opened_at DESC)"], ["tickets(workspace_id, opened_at)"]),
        ("shop", "SELECT r.id, r.rating, r.helpful, r.created_at FROM reviews AS r WHERE r.product_id = 501 ORDER BY r.rating DESC, r.created_at ASC LIMIT 10",
         ["reviews(product_id, rating DESC, created_at)"], ["reviews(rating, created_at)"])]),
    ("latest-child-scalar", [
        ("fleet", "SELECT v.id, v.plate, (SELECT p.speed FROM pings p WHERE p.vehicle_id = v.id ORDER BY p.recorded_at DESC LIMIT 1) AS last_speed FROM vehicles v WHERE v.depot_id = 7 AND v.model = 'van-s'",
         ["pings(vehicle_id, recorded_at)"], ["vehicles(depot_id, model)"]),
        ("desk", "SELECT t.id, t.subject, (SELECT e.kind FROM ticket_events e WHERE e.ticket_id = t.id ORDER BY e.created_at DESC LIMIT 1) AS last_event FROM tickets t WHERE t.workspace_id = 340 AND t.state = 'waiting'",
         ["ticket_events(ticket_id, created_at)"], ["tickets(workspace_id, state, subject)"])]),
    ("lateral-top-n", [
        ("fleet", "SELECT v.id, v.plate, s.kind, s.cost FROM vehicles v JOIN LATERAL (SELECT l.kind, l.cost FROM service_logs l WHERE l.vehicle_id = v.id ORDER BY l.serviced_on DESC, l.id DESC LIMIT 3) s ON TRUE WHERE v.depot_id = 3",
         ["service_logs(vehicle_id, serviced_on)"], ["service_logs(serviced_on)"]),
        ("clinic", "SELECT v.id, v.visited_at, rx.drug_code, rx.dose FROM visits v JOIN LATERAL (SELECT p.drug_code, p.dose FROM prescriptions p WHERE p.visit_id = v.id ORDER BY p.dose DESC LIMIT 2) rx ON TRUE WHERE v.patient_id BETWEEN 100 AND 110",
         ["prescriptions(visit_id, dose)"], ["prescriptions(dose)"])]),
    ("recursive-tree", [
        ("shop", "WITH RECURSIVE tree AS (SELECT id, name, 0 AS depth FROM customers WHERE id = 15 UNION ALL SELECT c.id, c.name, tree.depth + 1 FROM customers c JOIN tree ON c.referrer_id = tree.id WHERE tree.depth < 6) SELECT id, name, depth FROM tree",
         ["customers(referrer_id)"], ["customers(name)"]),
        ("desk", "WITH RECURSIVE chain AS (SELECT id, subject, 1 AS lvl FROM tickets WHERE id = 42 UNION ALL SELECT k.id, k.subject, chain.lvl + 1 FROM tickets k INNER JOIN chain ON k.parent_id = chain.id WHERE chain.lvl < 5) SELECT COUNT(*) AS descendants FROM chain",
         ["tickets(parent_id)"], ["tickets(subject)"])]),
    ("anti-join", [
        ("shop", "SELECT p.id, p.sku FROM products p LEFT JOIN order_items i ON i.product_id = p.id WHERE i.id IS NULL AND p.category_id = 9",
         ["order_items(product_id)"], ["products(category_id, sku)"]),
        ("clinic", "SELECT v.id, v.visited_at, v.fee FROM visits v LEFT JOIN prescriptions rx ON rx.visit_id = v.id WHERE v.doctor_id = 33 AND rx.id IS NULL",
         ["prescriptions(visit_id)"], ["visits(doctor_id, fee)"])]),
    ("exists-two-columns", [
        ("clinic", "SELECT p.id, p.name FROM patients p WHERE p.birth_on >= '2020-06-01' AND EXISTS (SELECT 1 FROM prescriptions x JOIN visits v ON v.id = x.visit_id WHERE v.patient_id = p.id AND x.days > 85)",
         ["prescriptions(visit_id, days)", "prescriptions(visit_id)"], ["patients(birth_on, name)"]),
        ("desk", "SELECT m.id, m.email FROM members m WHERE m.workspace_id = 77 AND EXISTS (SELECT 1 FROM tickets t WHERE t.requester_id = m.id AND t.state = 'open')",
         ["tickets(requester_id, state)", "tickets(requester_id)"], ["members(workspace_id, email)"])]),
    ("soft-delete-page", [
        ("desk", "SELECT id, email, last_seen_at FROM members WHERE workspace_id = 12 AND deleted_at IS NULL ORDER BY last_seen_at DESC LIMIT 25",
         ["members(workspace_id, deleted_at, last_seen_at)"], ["members(role)"]),
        ("shop", "SELECT id, order_no, total FROM orders WHERE customer_id = 77 AND shipped_at IS NULL ORDER BY total DESC LIMIT 10",
         ["orders(customer_id, shipped_at, total)"], ["orders(shipped_at)"])]),
    ("rare-value", [
        ("shop", "SELECT id, order_no, customer_id, memo FROM orders WHERE status = 'hold'", ["orders(status)"], ["orders(created_at, status)"]),
        ("clinic", "SELECT id, patient_id, note FROM visits WHERE outcome = 'transfer' AND dept = 'ortho'", ["visits(outcome)", "visits(outcome, dept)", "visits(dept, outcome)"], ["visits(dept)"])]),
    ("conditional-aggregate", [
        ("shop", "SELECT status, COUNT(*) AS orders, SUM(total) AS amount, SUM(CASE WHEN coupon_code IS NOT NULL THEN 1 ELSE 0 END) AS with_coupon FROM orders WHERE created_at >= '2026-03-01' AND created_at < '2026-04-01' GROUP BY status",
         ["orders(created_at, status, total, coupon_code)"], ["orders(status)"]),
        ("clinic", "SELECT v.dept, SUM(IF(v.outcome = 'admit', v.fee, 0)) AS admitted_fee, COUNT(*) AS visits FROM visits v WHERE v.visited_at BETWEEN '2025-05-01' AND '2025-06-15' GROUP BY v.dept",
         ["visits(visited_at, dept, outcome, fee)"], ["visits(dept)"])]),
    ("daily-rollup", [
        ("fleet", "SELECT DATE(recorded_at) AS day, AVG(speed) AS avg_speed, MAX(fuel_pct) AS max_fuel FROM pings WHERE recorded_at >= '2026-07-01' AND recorded_at < '2026-07-21' GROUP BY DATE(recorded_at)",
         ["pings(recorded_at, speed, fuel_pct)"], ["pings(speed)"]),
        ("shop", "SELECT DATE_FORMAT(o.created_at, '%Y-%m-%d') AS d, SUM(o.total) AS revenue FROM orders o WHERE o.created_at >= '2026-02-01' AND o.created_at < '2026-03-10' GROUP BY d ORDER BY d",
         ["orders(created_at, total)"], ["orders(total)"])]),
    ("count-distinct-range", [
        ("clinic", "SELECT COUNT(DISTINCT patient_id) AS patients FROM visits WHERE visited_at >= '2025-04-01' AND visited_at < '2025-05-10'",
         ["visits(visited_at, patient_id)"], ["visits(patient_id, visited_at)"]),
        ("desk", "SELECT COUNT(DISTINCT t.requester_id) AS askers FROM tickets t WHERE t.opened_at >= '2026-05-01' AND t.opened_at < '2026-06-10'",
         ["tickets(opened_at, requester_id)"], ["tickets(requester_id)"])]),
    ("window-lag-one-device", [
        ("fleet", "SELECT id, recorded_at, fuel_pct, LAG(fuel_pct) OVER (ORDER BY recorded_at) AS prev_fuel FROM pings WHERE vehicle_id = 321 ORDER BY recorded_at",
         ["pings(vehicle_id, recorded_at)"], ["pings(fuel_pct)"]),
        ("clinic", "SELECT l.id, l.taken_at, l.value, l.value - LAG(l.value) OVER (ORDER BY l.taken_at) AS diff FROM lab_results l WHERE l.chart_no = 'P0004321' AND l.test_code = 'LDL'",
         ["lab_results(chart_no, test_code, taken_at)", "lab_results(chart_no)"], ["lab_results(test_code)"])]),
    ("window-outer-filter", [
        ("desk", "SELECT ranked.id, ranked.kind, ranked.created_at FROM (SELECT e.id, e.ticket_id, e.kind, e.created_at, ROW_NUMBER() OVER (PARTITION BY e.ticket_id ORDER BY e.created_at DESC) AS rn FROM ticket_events e) ranked WHERE ranked.ticket_id = 9001 AND ranked.rn = 1",
         ["ticket_events(ticket_id, created_at)", "ticket_events(ticket_id)"], ["ticket_events(created_at)"]),
        ("fleet", "SELECT x.kind, x.cost FROM (SELECT s.vehicle_id, s.kind, s.cost, RANK() OVER (PARTITION BY s.vehicle_id ORDER BY s.cost DESC) AS pos FROM service_logs s) x WHERE x.vehicle_id = 88 AND x.pos <= 3",
         ["service_logs(vehicle_id, cost)", "service_logs(vehicle_id)"], ["service_logs(cost)"])]),
    ("self-join-duplicates", [
        ("shop", "SELECT a.id, b.id AS other_id, a.phone FROM customers a JOIN customers b ON a.phone = b.phone AND a.id < b.id WHERE a.country = 'IS'",
         ["customers(phone)"], ["customers(country)"]),
        ("clinic", "SELECT p1.id, p2.id AS twin_id FROM patients p1 INNER JOIN patients p2 ON p2.phone = p1.phone AND p2.id > p1.id WHERE p1.birth_on BETWEEN '1990-01-01' AND '1990-03-31'",
         ["patients(phone)"], ["patients(birth_on, phone)"])]),
    ("two-ranges", [
        ("fleet", "SELECT id, vehicle_id, distance_km, started_at FROM trips WHERE started_at >= '2026-02-01' AND distance_km > 998", ["trips(distance_km)"], ["trips(started_at)", "trips(started_at, distance_km)"]),
        ("shop", "SELECT p.id, p.name, p.price, p.stock FROM products p WHERE p.price < 5 AND p.stock > 100", ["products(price)", "products(price, stock)"], ["products(stock)"])]),
    ("in-list-range", [
        ("desk", "SELECT id, subject, opened_at FROM tickets WHERE workspace_id IN (12, 13, 14) AND state = 'open' AND opened_at >= '2026-11-20'",
         ["tickets(workspace_id, state, opened_at)", "tickets(state, workspace_id, opened_at)"], ["tickets(state)"]),
        ("fleet", "SELECT s.id, s.vehicle_id, s.cost FROM service_logs s WHERE s.kind IN ('tire', 'brake') AND s.cost >= 905",
         ["service_logs(kind, cost)", "service_logs(cost)"], ["service_logs(vehicle_id)"])]),
    ("deep-join-chain", [
        ("clinic", "SELECT p.name, v.visited_at, d.name AS doctor, rx.drug_code FROM patients p JOIN visits v ON v.patient_id = p.id JOIN doctors d ON d.id = v.doctor_id JOIN prescriptions rx ON rx.visit_id = v.id WHERE p.chart_no = 'P0001234'",
         ["prescriptions(visit_id)"], ["visits(patient_id, doctor_id)"]),
        ("shop", "SELECT pr.name, SUM(oi.qty) AS sold FROM products pr JOIN order_items oi ON oi.product_id = pr.id JOIN orders o ON o.id = oi.order_id WHERE pr.sku = 'JAR-000123' OR pr.sku = 'JAR-000456' OR pr.id = 88 GROUP BY pr.name",
         ["order_items(product_id)"], ["orders(status)"])]),
    ("union-branch", [
        ("fleet", "SELECT 'trip' AS kind, t.id, t.started_at AS happened FROM trips t WHERE t.vehicle_id = 45 UNION ALL SELECT 'ping', p.id, p.recorded_at FROM pings p WHERE p.vehicle_id = 45 AND p.event_type = 'crash'",
         ["pings(vehicle_id)", "pings(vehicle_id, event_type)", "pings(event_type, vehicle_id)"], ["trips(vehicle_id, started_at)"]),
        ("desk", "SELECT id, 'asked' AS how FROM tickets WHERE requester_id = 777 UNION SELECT ticket_id, 'acted' FROM ticket_events WHERE actor_id = 777",
         ["tickets(requester_id)"], ["ticket_events(actor_id, ticket_id)"])]),
    ("json-generated-column", [
        ("shop", "SELECT id, sku, price FROM products WHERE attrs->>'$.brand' = 'b17'", ["products(brand)"], ["products(sku, price)"]),
        ("fleet", "SELECT id, vehicle_id, recorded_at FROM pings WHERE JSON_UNQUOTE(JSON_EXTRACT(meta, '$.fw')) = 'v42'", ["pings(firmware)"], ["pings(vehicle_id)"])]),
    ("tuple-in", [
        ("fleet", "SELECT id, vehicle_id, kind, cost FROM service_logs WHERE (vehicle_id, kind) IN ((5, 'tire'), (9, 'oil'), (412, 'brake'))",
         ["service_logs(vehicle_id, kind)", "service_logs(vehicle_id)", "service_logs(kind, vehicle_id)"], ["service_logs(cost)"]),
        ("clinic", "SELECT id, value, taken_at FROM lab_results WHERE (chart_no, test_code) IN (('P0000100', 'LDL'), ('P0000200', 'CRP'))",
         ["lab_results(chart_no, test_code)", "lab_results(chart_no)", "lab_results(test_code, chart_no)"], ["lab_results(test_code)"])]),
    ("having-aggregate-in", [
        ("shop", "SELECT c.id, c.email FROM customers c WHERE c.country = 'IS' AND c.id IN (SELECT r.customer_id FROM reviews r GROUP BY r.customer_id HAVING COUNT(*) >= 5)",
         ["reviews(customer_id)"], ["customers(email, country)"]),
        ("clinic", "SELECT d.id, d.name FROM doctors d WHERE d.dept = 'neuro' AND d.staff_no IN (SELECT l.staff_no FROM lab_results l WHERE l.flagged = 1 GROUP BY l.staff_no HAVING COUNT(*) > 4)",
         ["lab_results(flagged)", "lab_results(flagged, staff_no)"], ["doctors(dept)"])]),
]

REWRITE = [
    ("row-constructor-keyset", [
        ("desk", "SELECT id, subject, opened_at FROM tickets WHERE (opened_at, id) < ('2026-02-10 00:00:00', 23000) ORDER BY opened_at DESC, id DESC LIMIT 20",
         ["SELECT id, subject, opened_at FROM tickets WHERE opened_at <= '2026-02-10 00:00:00' AND (opened_at < '2026-02-10 00:00:00' OR id < 23000) ORDER BY opened_at DESC, id DESC LIMIT 20"],
         ["tickets(opened_at, id)"]),
        ("clinic", "SELECT id, patient_id, visited_at FROM visits WHERE (visited_at, doctor_id) > ('2026-11-20 00:00:00', 100) ORDER BY visited_at, doctor_id LIMIT 50",
         ["SELECT id, patient_id, visited_at FROM visits WHERE visited_at >= '2026-11-20 00:00:00' AND (visited_at > '2026-11-20 00:00:00' OR doctor_id > 100) ORDER BY visited_at, doctor_id LIMIT 50"],
         ["visits(doctor_id, visited_at)"])]),
    ("coalesce-on-column", [
        ("fleet", "SELECT id, vehicle_id, kind, next_due_on FROM service_logs WHERE COALESCE(next_due_on, '1970-01-01') >= '2027-04-20'",
         ["SELECT id, vehicle_id, kind, next_due_on FROM service_logs WHERE next_due_on >= '2027-04-20'"], ["service_logs(next_due_on, kind)"]),
        ("shop", "SELECT s.id, s.tracking_no FROM shipments s WHERE IFNULL(s.promised_on, '2000-01-01') = '2026-08-08' AND s.status = 'moving'",
         ["SELECT s.id, s.tracking_no FROM shipments s WHERE s.promised_on = '2026-08-08' AND s.status = 'moving'"], ["shipments(promised_on, status)"])]),
    ("month-and-year", [
        ("desk", "SELECT id, invoice_no, amount FROM invoices WHERE YEAR(issued_on) = 2026 AND MONTH(issued_on) = 3 AND status = 'disputed'",
         ["SELECT id, invoice_no, amount FROM invoices WHERE issued_on >= '2026-03-01' AND issued_on < '2026-04-01' AND status = 'disputed'"], ["invoices(issued_on, status)"]),
        ("clinic", "SELECT p.id, p.name FROM patients p WHERE YEAR(p.birth_on) = 1984 AND MONTH(p.birth_on) = 11 AND p.region = 'jeju'",
         ["SELECT p.id, p.name FROM patients p WHERE p.birth_on >= '1984-11-01' AND p.birth_on < '1984-12-01' AND p.region = 'jeju'"], ["patients(birth_on, region)"])]),
    ("string-prefix-function", [
        ("shop", "SELECT id, sku, name FROM products WHERE LEFT(sku, 6) = 'TOY-01'", ["SELECT id, sku, name FROM products WHERE sku LIKE 'TOY-01%'"], ["products(sku, name)"]),
        ("fleet", "SELECT id, route_code, distance_km FROM trips WHERE SUBSTRING(route_code, 1, 9) = 'NORTH-004'", ["SELECT id, route_code, distance_km FROM trips WHERE route_code LIKE 'NORTH-004%'"], ["trips(route_code, distance_km)"])]),
    ("date-arithmetic", [
        ("desk", "SELECT id, workspace_id, amount FROM invoices WHERE DATE_ADD(issued_on, INTERVAL 30 DAY) > '2026-12-28'",
         ["SELECT id, workspace_id, amount FROM invoices WHERE issued_on > '2026-12-28' - INTERVAL 30 DAY"], ["invoices(status)"]),
        ("shop", "SELECT id, order_no, total FROM orders WHERE DATEDIFF('2026-12-13', created_at) BETWEEN 0 AND 1",
         ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-12-12' AND created_at < '2026-12-14'"], ["orders(status)"])]),
    ("join-type-mismatch", [
        ("shop", "SELECT s.id, s.tracking_no, o.total FROM shipments s JOIN orders o ON o.order_no = s.order_ref WHERE s.promised_on = '2026-05-05'",
         ["SELECT s.id, s.tracking_no, o.total FROM shipments s JOIN orders o ON o.order_no = CAST(s.order_ref AS CHAR) WHERE s.promised_on = '2026-05-05'"], ["orders(order_no, total)"]),
        ("shop", "SELECT o.id, o.status, o.total FROM orders o WHERE o.order_no = (SELECT s.order_ref FROM shipments s WHERE s.tracking_no = 'T000012345')",
         ["SELECT o.id, o.status, o.total FROM orders o WHERE o.order_no = (SELECT CAST(s.order_ref AS CHAR) FROM shipments s WHERE s.tracking_no = 'T000012345')"], ["orders(order_no, status)"])]),
    ("aggregate-all-then-join", [
        ("shop", "WITH spend AS (SELECT customer_id, SUM(total) AS amount, COUNT(*) AS cnt FROM orders GROUP BY customer_id) SELECT c.id, c.name, s.amount, s.cnt FROM customers c JOIN spend s ON s.customer_id = c.id WHERE c.email IN ('user10@mail.test', 'user11@mail.test', 'user12@mail.test')",
         ["SELECT c.id, c.name, SUM(o.total) AS amount, COUNT(*) AS cnt FROM customers c JOIN orders o ON o.customer_id = c.id WHERE c.email IN ('user10@mail.test', 'user11@mail.test', 'user12@mail.test') GROUP BY c.id, c.name"],
         ["customers(name)"]),
        ("clinic", "SELECT p.name, a.visits, a.fees FROM patients p JOIN (SELECT patient_id, COUNT(*) AS visits, SUM(fee) AS fees FROM visits GROUP BY patient_id) a ON a.patient_id = p.id WHERE p.chart_no = 'P0000777'",
         ["SELECT p.name, COUNT(*) AS visits, SUM(v.fee) AS fees FROM patients p JOIN visits v ON v.patient_id = p.id WHERE p.chart_no = 'P0000777' GROUP BY p.id, p.name"], ["patients(chart_no, name)"])]),
    ("or-across-join", [
        ("desk", "SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE w.slug = 'team-00042' OR i.invoice_no = 'INV00001234'",
         ["SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE w.slug = 'team-00042' UNION SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE i.invoice_no = 'INV00001234'"],
         ["invoices(invoice_no, workspace_id)"]),
        ("fleet", "SELECT t.id, t.route_code, v.plate FROM trips t JOIN vehicles v ON v.id = t.vehicle_id WHERE v.plate = 'PUS-00020' OR t.driver_id = 5150",
         ["SELECT t.id, t.route_code, v.plate FROM trips t JOIN vehicles v ON v.id = t.vehicle_id WHERE v.plate = 'PUS-00020' UNION SELECT t.id, t.route_code, v.plate FROM trips t JOIN vehicles v ON v.id = t.vehicle_id WHERE t.driver_id = 5150"],
         ["trips(driver_id, vehicle_id)"])]),
    ("latest-row-window", [
        ("fleet", "SELECT z.id, z.vehicle_id, z.status, z.remark FROM (SELECT t.id, t.vehicle_id, t.status, t.remark, ROW_NUMBER() OVER (PARTITION BY t.vehicle_id ORDER BY t.id DESC) AS rn FROM trips t) z WHERE z.rn = 1",
         ["SELECT t.id, t.vehicle_id, t.status, t.remark FROM trips t JOIN (SELECT vehicle_id, MAX(id) AS id FROM trips GROUP BY vehicle_id) m ON m.id = t.id"], ["trips(status)"]),
        ("shop", "WITH ranked AS (SELECT r.product_id, r.id, r.body, ROW_NUMBER() OVER (PARTITION BY r.product_id ORDER BY r.id DESC) AS pos FROM reviews r) SELECT product_id, id, body FROM ranked WHERE pos = 1",
         ["SELECT r.product_id, r.id, r.body FROM reviews r JOIN (SELECT product_id, MAX(id) AS id FROM reviews GROUP BY product_id) m ON m.id = r.id"], ["reviews(rating)"])]),
    ("union-then-limit", [
        ("desk", "SELECT x.id, x.happened FROM (SELECT id, opened_at AS happened FROM tickets UNION ALL SELECT id, published_at FROM articles) x ORDER BY x.happened DESC LIMIT 20",
         ["SELECT x.id, x.happened FROM ((SELECT id, opened_at AS happened FROM tickets ORDER BY opened_at DESC LIMIT 20) UNION ALL (SELECT id, published_at FROM articles ORDER BY published_at DESC LIMIT 20)) x ORDER BY x.happened DESC LIMIT 20"],
         ["tickets(opened_at, state)"]),
        ("clinic", "SELECT 'visit' AS src, visited_at AS ts FROM visits UNION ALL SELECT 'lab', taken_at FROM lab_results ORDER BY ts DESC LIMIT 10",
         ["(SELECT 'visit' AS src, visited_at AS ts FROM visits ORDER BY visited_at DESC LIMIT 10) UNION ALL (SELECT 'lab', taken_at FROM lab_results ORDER BY taken_at DESC LIMIT 10) ORDER BY ts DESC LIMIT 10"],
         ["visits(outcome)"])]),
    ("lower-on-ci-column", [
        ("desk", "SELECT id, workspace_id, role FROM members WHERE LOWER(email) = 'member321@corp.test'", ["SELECT id, workspace_id, role FROM members WHERE email = 'member321@corp.test'"], ["members(email, role)"]),
        ("fleet", "SELECT v.id, v.model FROM vehicles v WHERE UPPER(v.plate) = 'PUS-00020'", ["SELECT v.id, v.model FROM vehicles v WHERE v.plate = 'PUS-00020'"], ["vehicles(plate, model)"])]),
    ("cast-on-column", [
        ("shop", "SELECT id, order_no, status FROM orders WHERE CAST(created_at AS DATE) = '2026-07-14'", ["SELECT id, order_no, status FROM orders WHERE created_at >= '2026-07-14' AND created_at < '2026-07-15'"], ["orders(status)"]),
        ("clinic", "SELECT id, chart_no, value FROM lab_results WHERE CONVERT(taken_at, DATE) = '2025-09-09' AND flagged = 1",
         ["SELECT id, chart_no, value FROM lab_results WHERE taken_at >= '2025-09-09' AND taken_at < '2025-09-10' AND flagged = 1"], ["lab_results(value)"])]),
    ("count-instead-of-exists", [
        ("fleet", "SELECT d.id, d.name FROM drivers d WHERE (SELECT COUNT(*) FROM trips t WHERE t.driver_id = d.id) > 0 AND d.team_id < 150",
         ["SELECT d.id, d.name FROM drivers d WHERE EXISTS (SELECT 1 FROM trips t WHERE t.driver_id = d.id) AND d.team_id < 150"], ["drivers(team_id, name)"]),
        ("clinic", "SELECT d.id, d.name FROM doctors d WHERE (SELECT COUNT(v.id) FROM visits v WHERE v.doctor_id = d.id) >= 1",
         ["SELECT d.id, d.name FROM doctors d WHERE EXISTS (SELECT 1 FROM visits v WHERE v.doctor_id = d.id)"], ["doctors(name)"])]),
    ("bucket-division", [
        ("desk", "SELECT id, ticket_id, kind FROM ticket_events WHERE FLOOR(id / 1000) = 45", ["SELECT id, ticket_id, kind FROM ticket_events WHERE id >= 45000 AND id < 46000"], ["ticket_events(kind)"]),
        ("shop", "SELECT id, order_id, qty FROM order_items WHERE order_id DIV 100 = 730", ["SELECT id, order_id, qty FROM order_items WHERE order_id >= 73000 AND order_id < 73100"], ["order_items(order_id, qty)"])]),
    ("epoch-compare", [
        ("fleet", "SELECT id, vehicle_id, speed FROM pings WHERE UNIX_TIMESTAMP(recorded_at) >= 1796000000", ["SELECT id, vehicle_id, speed FROM pings WHERE recorded_at >= FROM_UNIXTIME(1796000000)"], ["pings(speed)"]),
        ("desk", "SELECT id, title, lang FROM articles WHERE UNIX_TIMESTAMP(published_at) BETWEEN 1780000000 AND 1780200000",
         ["SELECT id, title, lang FROM articles WHERE published_at BETWEEN FROM_UNIXTIME(1780000000) AND FROM_UNIXTIME(1780200000)"], ["articles(lang)"])]),
    ("concat-key", [
        ("shop", "SELECT id, total, status FROM orders WHERE CONCAT('ORD-', order_no) = 'ORD-512345'", ["SELECT id, total, status FROM orders WHERE order_no = '512345'"], ["orders(order_no, total)"]),
        ("desk", "SELECT id, amount, status FROM invoices WHERE CONCAT(invoice_no, '-KR') = 'INV00004321-KR'", ["SELECT id, amount, status FROM invoices WHERE invoice_no = 'INV00004321'"], ["invoices(invoice_no, amount)"])]),
]

NONE = [
    ("random-order", [
        ("shop", "SELECT id, name, price, attrs FROM products ORDER BY RAND() LIMIT 5", [], ["products(price)"]),
        ("desk", "SELECT a.id, a.title, a.body FROM articles a WHERE a.lang = 'en' ORDER BY RAND() LIMIT 3", [], ["articles(lang)"])]),
    ("common-value-export", [
        ("shop", "SELECT id, order_no, customer_id, total, memo, created_at FROM orders WHERE status <> 'cancelled'", [], ["orders(status)"]),
        ("fleet", "SELECT id, vehicle_id, driver_id, started_at, remark FROM trips WHERE status = 'done'", [], ["trips(status)"])]),
    ("primary-key-range", [
        ("clinic", "SELECT id, visit_id, drug_code, dose FROM prescriptions WHERE id BETWEEN 100000 AND 130000", [], ["prescriptions(drug_code, dose)"]),
        ("shop", "SELECT id, email, name, tier FROM customers WHERE id > 40000 ORDER BY id LIMIT 5000", [], ["customers(name)"])]),
    ("already-fast-lookup", [
        ("desk", "SELECT i.id, i.amount, w.slug FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE i.invoice_no = 'INV00000042'", [], ["invoices(invoice_no, amount)"]),
        ("fleet", "SELECT id, started_at, status FROM trips WHERE driver_id = 88 ORDER BY started_at DESC LIMIT 10", [], ["trips(driver_id, status)"])]),
    ("regex-search", [
        ("fleet", "SELECT id, vehicle_id, note FROM service_logs WHERE note REGEXP 'parts.*brake'", [], ["service_logs(vehicle_id)"]),
        ("shop", "SELECT id, product_id, body FROM reviews WHERE body LIKE '%broken%' OR body LIKE '%refund%'", [], ["reviews(rating)"])]),
    ("json-without-column", [
        ("desk", "SELECT id, ticket_id, payload FROM ticket_events WHERE payload->>'$.source' = 'api' AND payload->>'$.size' = '4999'", [], ["ticket_events(kind)"]),
        ("clinic", "SELECT id, chart_no, raw FROM lab_results WHERE JSON_EXTRACT(raw, '$.lot') = 77", [], ["lab_results(chart_no)"])]),
    ("running-total", [
        ("shop", "SELECT id, order_no, memo, SUM(total) OVER (ORDER BY id) AS running FROM orders", [], ["orders(total)"]),
        ("clinic", "SELECT v.id, v.dept, v.outcome, v.fee, v.note, AVG(v.fee) OVER (ORDER BY v.id ROWS BETWEEN 6 PRECEDING AND CURRENT ROW) AS moving FROM visits v", [], ["visits(fee)"])]),
    ("columns-of-same-row", [
        ("shop", "SELECT id, order_no, memo, created_at, shipped_at FROM orders WHERE shipped_at > created_at + INTERVAL 110 HOUR", [], ["orders(shipped_at)"]),
        ("fleet", "SELECT id, remark, started_at, ended_at FROM trips WHERE TIMESTAMPDIFF(MINUTE, started_at, ended_at) > 340", [], ["trips(ended_at)"])]),
    ("full-export-join", [
        ("desk", "SELECT w.slug, a.id, a.title, a.body FROM articles a JOIN workspaces w ON w.id = a.workspace_id", [], ["articles(title)"]),
        ("clinic", "SELECT v.id, v.note, p.name, p.phone FROM visits v JOIN patients p ON p.id = v.patient_id", [], ["visits(patient_id, visited_at)"])]),
    ("computed-order", [
        ("fleet", "SELECT id, route_code, status, distance_km, remark FROM trips ORDER BY distance_km * 0.62 + LENGTH(remark) DESC LIMIT 20", [], ["trips(distance_km)"]),
        ("shop", "SELECT id, body, helpful FROM reviews ORDER BY helpful / LENGTH(body) DESC, id LIMIT 10", [], ["reviews(helpful)"])]),
]

TYPES = [(kind, group, cases) for group, types in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for kind, cases in types]
