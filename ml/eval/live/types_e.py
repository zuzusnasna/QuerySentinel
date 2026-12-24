"""다섯 번째 봉인 세트의 유형. 형식은 types_a.py와 같고, 앞의 네 파일과 기존 86건에 없는 유형만 담는다."""

INDEX = [
    ("case-in-order-by", [
        ("desk", "SELECT id, subject, state, opened_at FROM tickets WHERE assignee_id = 3107 ORDER BY CASE state WHEN 'open' THEN 0 WHEN 'waiting' THEN 1 ELSE 2 END, opened_at", ["tickets(assignee_id)", "tickets(assignee_id, opened_at)"], ["tickets(opened_at, assignee_id)"]),
        ("clinic", "SELECT p.id, p.drug_code, p.dose, p.days FROM prescriptions p WHERE p.visit_id = 90210 ORDER BY CASE WHEN p.days > 30 THEN 0 ELSE 1 END, p.drug_code", ["prescriptions(visit_id)", "prescriptions(visit_id, drug_code)"], ["prescriptions(days)"])]),
    ("single-parent-average", [
        ("shop", "SELECT AVG(rating) AS avg_rating, COUNT(*) AS n FROM reviews WHERE customer_id = 20417", ["reviews(customer_id)", "reviews(customer_id, rating)"], ["reviews(rating)"]),
        ("fleet", "SELECT ROUND(AVG(p.speed), 1) AS avg_speed, MAX(p.speed) AS top_speed FROM pings p WHERE p.vehicle_id = 1402", ["pings(vehicle_id)", "pings(vehicle_id, speed)"], ["pings(speed)"])]),
    ("share-of-subtotal", [
        ("fleet", "SELECT id, kind, cost, cost / (SELECT SUM(cost) FROM service_logs WHERE vehicle_id = 733) AS share FROM service_logs WHERE vehicle_id = 733", ["service_logs(vehicle_id)", "service_logs(vehicle_id, cost)"], ["service_logs(cost)"]),
        ("shop", "SELECT i.order_id, i.qty * 100 / t.total_qty AS pct FROM order_items i CROSS JOIN (SELECT SUM(qty) AS total_qty FROM order_items WHERE product_id = 12345) t WHERE i.product_id = 12345", ["order_items(product_id)", "order_items(product_id, qty)"], ["order_items(qty)"])]),
    ("no-recent-child", [
        ("desk", "SELECT m.id, m.email FROM members m WHERE m.workspace_id = 1204 AND NOT EXISTS (SELECT 1 FROM tickets t WHERE t.requester_id = m.id AND t.opened_at >= '2026-06-01')", ["tickets(requester_id)", "tickets(requester_id, opened_at)"], ["tickets(state)"]),
        ("clinic", "SELECT v.id, v.visited_at FROM visits v WHERE v.patient_id BETWEEN 5000 AND 5005 AND NOT EXISTS (SELECT 1 FROM prescriptions p WHERE p.visit_id = v.id AND p.issued_at > '2025-09-01')", ["prescriptions(visit_id)", "prescriptions(visit_id, issued_at)"], ["prescriptions(dose)"])]),
    ("distinct-visitors-of-one", [
        ("shop", "SELECT COUNT(DISTINCT order_id) AS orders FROM order_items WHERE product_id = 8080", ["order_items(product_id)", "order_items(product_id, order_id)"], ["order_items(qty)"]),
        ("desk", "SELECT COUNT(DISTINCT e.actor_id) AS people FROM ticket_events e WHERE e.ticket_id = 150021", ["ticket_events(ticket_id)", "ticket_events(ticket_id, actor_id)"], ["ticket_events(kind)"])]),
    ("latest-per-group-all", [
        ("fleet", "SELECT s.vehicle_id, s.serviced_on, s.kind FROM service_logs s JOIN (SELECT vehicle_id, MAX(serviced_on) AS last_on FROM service_logs GROUP BY vehicle_id) x ON x.vehicle_id = s.vehicle_id AND x.last_on = s.serviced_on", ["service_logs(vehicle_id, serviced_on)"], ["service_logs(cost)"]),
        ("desk", "SELECT a.workspace_id, a.id, a.title FROM articles a JOIN (SELECT workspace_id, MAX(views) AS top FROM articles GROUP BY workspace_id) b ON b.workspace_id = a.workspace_id AND b.top = a.views", ["articles(workspace_id, views)"], ["articles(lang)"])]),
    ("prefix-search-join", [
        ("fleet", "SELECT d.name, t.id, t.route_code FROM drivers d JOIN trips t ON t.driver_id = d.id WHERE d.license_no LIKE 'L000073%' AND t.started_at >= '2026-12-01'", ["drivers(license_no)"], ["drivers(team_id)"]),
        ("shop", "SELECT p.name, r.rating, r.created_at FROM products p JOIN reviews r ON r.product_id = p.id WHERE p.name LIKE 'Product 3999%'", ["products(name)"], ["products(price)"])]),
    ("combined-equalities", [
        ("shop", "SELECT id, product_id, created_at FROM reviews WHERE rating = 4 AND helpful = 187", ["reviews(helpful)", "reviews(helpful, rating)", "reviews(rating, helpful)"], ["reviews(rating)"]),
        ("clinic", "SELECT p.id, p.visit_id, p.issued_at FROM prescriptions p WHERE p.dose = 250 AND p.days = 14", ["prescriptions(dose)", "prescriptions(dose, days)", "prescriptions(days, dose)"], ["prescriptions(issued_at)"])]),
    ("open-ended-period", [
        ("fleet", "SELECT id, kind, next_due_on FROM service_logs WHERE vehicle_id = 2210 AND (next_due_on IS NULL OR next_due_on > '2026-10-01')", ["service_logs(vehicle_id)", "service_logs(vehicle_id, next_due_on)"], ["service_logs(serviced_on)"]),
        ("desk", "SELECT t.id, t.subject, t.closed_at FROM tickets t WHERE t.requester_id = 9120 AND (t.closed_at IS NULL OR t.closed_at >= '2026-11-01')", ["tickets(requester_id)", "tickets(requester_id, closed_at)"], ["tickets(priority)"])]),
    ("json-filter-after-equality", [
        ("fleet", "SELECT id, recorded_at, speed FROM pings WHERE vehicle_id = 615 AND meta->>'$.src' = 'cell'", ["pings(vehicle_id)"], ["pings(speed)"]),
        ("desk", "SELECT e.id, e.kind, e.created_at FROM ticket_events e WHERE e.ticket_id = 77123 AND JSON_EXTRACT(e.payload, '$.size') > 1000", ["ticket_events(ticket_id)"], ["ticket_events(created_at)"])]),
    ("per-day-count-of-one", [
        ("fleet", "SELECT DATE(recorded_at) AS day, COUNT(*) AS n FROM pings WHERE vehicle_id = 3055 GROUP BY DATE(recorded_at) ORDER BY day", ["pings(vehicle_id)", "pings(vehicle_id, recorded_at)"], ["pings(fuel_pct)"]),
        ("clinic", "SELECT DATE_FORMAT(l.taken_at, '%Y-%m') AS month, COUNT(*) AS tests FROM lab_results l WHERE l.chart_no = 'P0031415' GROUP BY month", ["lab_results(chart_no)", "lab_results(chart_no, taken_at)"], ["lab_results(test_code)"])]),
    ("next-row-after", [
        ("fleet", "SELECT id, recorded_at, speed FROM pings WHERE vehicle_id = 4100 AND recorded_at > '2026-06-03 12:00:00' ORDER BY recorded_at LIMIT 1", ["pings(vehicle_id, recorded_at)", "pings(vehicle_id)"], ["pings(speed)"]),
        ("desk", "SELECT e.id, e.kind, e.created_at FROM ticket_events e WHERE e.ticket_id = 120500 AND e.id > 1000 ORDER BY e.id LIMIT 1", ["ticket_events(ticket_id)"], ["ticket_events(kind)"])]),
    ("status-breakdown-join", [
        ("desk", "SELECT m.role, SUM(CASE WHEN t.state = 'open' THEN 1 ELSE 0 END) AS open_n, SUM(CASE WHEN t.state = 'closed' THEN 1 ELSE 0 END) AS closed_n FROM members m JOIN tickets t ON t.assignee_id = m.id WHERE m.workspace_id = 88 GROUP BY m.role", ["tickets(assignee_id)", "tickets(assignee_id, state)"], ["tickets(priority)"]),
        ("shop", "SELECT p.category_id, SUM(IF(i.qty >= 3, 1, 0)) AS big, COUNT(*) AS lines_n FROM products p JOIN order_items i ON i.product_id = p.id WHERE p.seller_id = 640 GROUP BY p.category_id", ["order_items(product_id)", "order_items(product_id, qty)"], ["order_items(unit_price)"])]),
    ("exists-flag-column", [
        ("shop", "SELECT o.id, o.order_no, EXISTS (SELECT 1 FROM shipments s WHERE s.order_ref = o.id + 500000) AS has_shipment FROM orders o WHERE o.customer_id = 31007", ["shipments(order_ref)"], ["shipments(carrier)"]),
        ("clinic", "SELECT v.id, v.fee, EXISTS (SELECT 1 FROM prescriptions p WHERE p.visit_id = v.id AND p.days >= 60) AS long_term FROM visits v WHERE v.patient_id = 40404", ["prescriptions(visit_id)", "prescriptions(visit_id, days)"], ["prescriptions(days)"])]),
]

REWRITE = [
    ("date-format-hour", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE DATE_FORMAT(created_at, '%Y-%m-%d %H') = '2026-05-17 14'", ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-05-17 14:00:00' AND created_at < '2026-05-17 15:00:00'"], ["orders(total)"]),
        ("fleet", "SELECT p.vehicle_id, p.speed FROM pings p WHERE DATE_FORMAT(p.recorded_at, '%Y%m%d%H') = '2026090921'", ["SELECT p.vehicle_id, p.speed FROM pings p WHERE p.recorded_at >= '2026-09-09 21:00:00' AND p.recorded_at < '2026-09-09 22:00:00'"], ["pings(speed)"])]),
    ("year-in-list", [
        ("clinic", "SELECT id, name, region FROM patients WHERE YEAR(birth_on) IN (1961, 1988)", ["SELECT id, name, region FROM patients WHERE (birth_on >= '1961-01-01' AND birth_on < '1962-01-01') OR (birth_on >= '1988-01-01' AND birth_on < '1989-01-01')"], ["patients(region)"]),
        ("clinic", "SELECT p.region, COUNT(*) AS n FROM patients p WHERE YEAR(p.birth_on) IN (1999, 2000, 2001) GROUP BY p.region", ["SELECT p.region, COUNT(*) AS n FROM patients p WHERE p.birth_on >= '1999-01-01' AND p.birth_on < '2002-01-01' GROUP BY p.region"], ["patients(name)"])]),
    ("year-week", [
        ("shop", "SELECT id, order_no, status FROM orders WHERE YEARWEEK(created_at, 1) = 202615", ["SELECT id, order_no, status FROM orders WHERE created_at >= '2026-04-06' AND created_at < '2026-04-13'"], ["orders(status)"]),
        ("desk", "SELECT i.id, i.invoice_no, i.amount FROM invoices i WHERE YEARWEEK(i.issued_on, 1) = 202620", ["SELECT i.id, i.invoice_no, i.amount FROM invoices i WHERE i.issued_on >= '2026-05-11' AND i.issued_on < '2026-05-18'"], ["invoices(amount)"])]),
    ("nullif-on-column", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE NULLIF(customer_id, 0) = 15151", ["SELECT id, order_no, total FROM orders WHERE customer_id = 15151"], ["orders(total)"]),
        ("clinic", "SELECT p.id, p.dose, p.days FROM prescriptions p WHERE NULLIF(p.drug_code, '') = 'D0123'", ["SELECT p.id, p.dose, p.days FROM prescriptions p WHERE p.drug_code = 'D0123'"], ["prescriptions(dose)"])]),
    ("timediff-text", [
        ("fleet", "SELECT id, vehicle_id, fuel_pct FROM pings WHERE TIMEDIFF('2026-12-03 04:00:00', recorded_at) < '02:00:00'", ["SELECT id, vehicle_id, fuel_pct FROM pings WHERE recorded_at > '2026-12-03 04:00:00' - INTERVAL 2 HOUR"], ["pings(fuel_pct)"]),
        ("desk", "SELECT t.id, t.subject FROM tickets t WHERE TIMEDIFF(t.opened_at, '2026-12-12 00:00:00') >= '12:00:00'", ["SELECT t.id, t.subject FROM tickets t WHERE t.opened_at >= '2026-12-12 12:00:00'"], ["tickets(subject)"])]),
    ("add-zero-cast", [
        ("shop", "SELECT id, order_no, status FROM orders WHERE customer_id + 0 = 27182", ["SELECT id, order_no, status FROM orders WHERE customer_id = 27182"], ["orders(status)"]),
        ("clinic", "SELECT v.id, v.visited_at, v.outcome FROM visits v WHERE v.patient_id * 1 = 31415", ["SELECT v.id, v.visited_at, v.outcome FROM visits v WHERE v.patient_id = 31415"], ["visits(outcome)"])]),
    ("collate-on-column", [
        ("shop", "SELECT id, name, tier FROM customers WHERE email COLLATE utf8mb4_bin = 'user4242@mail.test'", ["SELECT id, name, tier FROM customers WHERE email = 'user4242@mail.test' AND email COLLATE utf8mb4_bin = 'user4242@mail.test'"], ["customers(name)"]),
        ("desk", "SELECT m.id, m.role FROM members m WHERE m.email COLLATE utf8mb4_bin = 'Member31000@corp.test'", ["SELECT m.id, m.role FROM members m WHERE m.email = 'Member31000@corp.test' AND m.email COLLATE utf8mb4_bin = 'Member31000@corp.test'"], ["members(role)"])]),
]

NONE = [
    ("weekday", [
        ("shop", "SELECT id, order_no, memo FROM orders WHERE DAYOFWEEK(created_at) = 1 AND memo LIKE '%note gift%'", [], []),
        ("fleet", "SELECT t.id, t.remark, t.distance_km FROM trips t WHERE WEEKDAY(t.started_at) = 6", [], [])]),
    ("random-sample", [
        ("desk", "SELECT id, subject, state, priority FROM tickets WHERE RAND() < 0.0002", [], []),
        ("clinic", "SELECT v.id, v.patient_id, v.visited_at, v.note, v.fee FROM visits v WHERE RAND() <= 0.0001", [], [])]),
    ("hash-of-column", [
        ("shop", "SELECT id, order_no, customer_id, memo FROM orders WHERE MD5(order_no) = 'c4ca4238a0b923820dcc509a6f75849b'", [], []),
        ("desk", "SELECT i.id, i.memo, i.amount FROM invoices i WHERE SHA2(i.invoice_no, 256) = SHA2('INV00001234', 256)", [], [])]),
    ("length-filter", [
        ("shop", "SELECT id, order_no, memo, total FROM orders WHERE CHAR_LENGTH(memo) = 10 AND CHAR_LENGTH(order_no) > 6", [], []),
        ("clinic", "SELECT v.id, v.patient_id, v.visited_at, v.note, v.outcome FROM visits v WHERE LENGTH(v.note) > 215", [], [])]),
    ("reversed-prefix", [
        ("shop", "SELECT id, carrier, tracking_no, status FROM shipments WHERE REVERSE(tracking_no) LIKE '7654%'", [], []),
        ("fleet", "SELECT d.id, d.name, d.license_no, d.team_id FROM drivers d WHERE REVERSE(d.license_no) LIKE '321%'", [], [])]),
    ("whole-amounts", [
        ("shop", "SELECT id, order_no, customer_id, total, memo FROM orders WHERE total = ROUND(total)", [], []),
        ("desk", "SELECT i.id, i.workspace_id, i.invoice_no, i.amount, i.memo FROM invoices i WHERE FLOOR(i.amount) = i.amount", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
