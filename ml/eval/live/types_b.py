"""두 번째 봉인 세트의 유형. 형식은 types_a.py와 같고, types_a.py와 기존 86건에 없는 유형만 담는다."""

INDEX = [
    ("two-column-join", [
        ("clinic", "SELECT a.id, b.id AS follow_up FROM visits a JOIN visits b ON b.doctor_id = a.doctor_id AND b.referred_from = a.id WHERE a.visited_at >= '2026-10-01' AND a.visited_at < '2026-10-03'",
         ["visits(referred_from)", "visits(referred_from, doctor_id)", "visits(doctor_id, referred_from)"], ["visits(patient_id, referred_from)"]),
        ("fleet", "SELECT s.id, s.kind, p.speed FROM service_logs s JOIN pings p ON p.vehicle_id = s.vehicle_id AND p.event_type = 'crash' WHERE s.next_due_on = '2026-02-14'",
         ["pings(vehicle_id, event_type)", "pings(event_type, vehicle_id)", "pings(vehicle_id)"], ["pings(speed)"])]),
    ("join-then-group", [
        ("shop", "SELECT c.id, c.name, COUNT(*) AS reviews, AVG(r.rating) AS avg_rating FROM customers c JOIN reviews r ON r.customer_id = c.id WHERE c.signup_at >= '2026-11-25' GROUP BY c.id, c.name",
         ["reviews(customer_id)", "reviews(customer_id, rating)"], ["customers(signup_at, name)"]),
        ("desk", "SELECT t.id, t.subject, COUNT(e.id) AS events FROM tickets t LEFT JOIN ticket_events e ON e.ticket_id = t.id WHERE t.workspace_id = 901 GROUP BY t.id, t.subject",
         ["ticket_events(ticket_id)"], ["tickets(workspace_id, subject)"])]),
    ("distinct-list", [
        ("shop", "SELECT DISTINCT seller_id FROM products", ["products(seller_id)"], ["products(name)"]),
        ("fleet", "SELECT DISTINCT p.vehicle_id FROM pings AS p", ["pings(vehicle_id)"], ["pings(speed)"])]),
    ("min-and-max", [
        ("shop", "SELECT MIN(created_at) AS first_at, MAX(created_at) AS last_at FROM reviews WHERE product_id = 501", ["reviews(product_id, created_at)"], ["reviews(created_at)"]),
        ("clinic", "SELECT MIN(l.value) AS lo, MAX(l.value) AS hi FROM lab_results l WHERE l.test_code = 'LDL' AND l.staff_no = 7123",
         ["lab_results(test_code, staff_no, value)", "lab_results(staff_no, test_code, value)", "lab_results(staff_no)"], ["lab_results(value)"])]),
    ("in-subquery-child", [
        ("fleet", "SELECT p.id, p.recorded_at, p.speed FROM pings p WHERE p.vehicle_id IN (SELECT v.id FROM vehicles v WHERE v.depot_id = 7 AND v.active = 0)", ["pings(vehicle_id)"], ["vehicles(depot_id, active)"]),
        ("shop", "SELECT id, order_id, qty FROM order_items WHERE product_id IN (SELECT id FROM products WHERE category_id = 12 AND stock < 20)", ["order_items(product_id)"], ["products(category_id, stock)"])]),
    ("newest-first-feed", [
        ("desk", "SELECT id, ticket_id, kind, payload FROM ticket_events ORDER BY created_at DESC, id DESC LIMIT 50", ["ticket_events(created_at)"], ["ticket_events(kind, created_at)"]),
        ("clinic", "SELECT x.id, x.drug_code, x.dose, x.issued_at FROM prescriptions x ORDER BY x.issued_at DESC, x.id DESC LIMIT 30", ["prescriptions(issued_at)"], ["prescriptions(drug_code, issued_at)"])]),
    ("above-own-average", [
        ("fleet", "SELECT s.id, s.vehicle_id, s.cost FROM service_logs s WHERE s.next_due_on = '2026-03-03' AND s.cost > (SELECT AVG(x.cost) FROM service_logs x WHERE x.vehicle_id = s.vehicle_id)",
         ["service_logs(vehicle_id)", "service_logs(vehicle_id, cost)"], ["service_logs(next_due_on, cost)"]),
        ("clinic", "SELECT l.id, l.chart_no, l.value FROM lab_results l WHERE l.taken_at >= '2026-06-01' AND l.taken_at < '2026-06-01 02:00:00' AND l.value >= (SELECT MAX(o.value) FROM lab_results o WHERE o.chart_no = l.chart_no)",
         ["lab_results(chart_no, value)", "lab_results(chart_no)"], ["lab_results(taken_at, value)"])]),
    ("right-join-child", [
        ("clinic", "SELECT v.id, v.fee, rx.drug_code FROM prescriptions rx RIGHT JOIN visits v ON rx.visit_id = v.id WHERE v.patient_id = 555", ["prescriptions(visit_id)"], ["visits(patient_id, fee)"]),
        ("shop", "SELECT p.id, p.name, i.qty FROM order_items i RIGHT JOIN products p ON i.product_id = p.id WHERE p.category_id = 5 AND p.stock < 5", ["order_items(product_id)"], ["products(name)"])]),
    ("except-set", [
        ("fleet", "SELECT id FROM vehicles WHERE depot_id = 3 EXCEPT SELECT vehicle_id FROM pings WHERE event_type = 'crash'", ["pings(event_type)", "pings(event_type, vehicle_id)"], ["pings(vehicle_id)"]),
        ("desk", "SELECT id FROM tickets WHERE workspace_id = 55 INTERSECT SELECT ticket_id FROM ticket_events WHERE kind = 'escalate'", ["ticket_events(kind)", "ticket_events(kind, ticket_id)"], ["tickets(workspace_id, id)"])]),
    ("mostly-null-present", [
        ("shop", "SELECT id, order_no, coupon_code, memo FROM orders WHERE coupon_code IS NOT NULL AND total > 890", ["orders(coupon_code, total)", "orders(total)", "orders(coupon_code)"], ["orders(status)"]),
        ("shop", "SELECT p.id, p.sku, p.discontinued_at FROM products p WHERE p.discontinued_at IS NOT NULL", ["products(discontinued_at)"], ["products(price)"])]),
    ("rarely-null-missing", [
        ("fleet", "SELECT id, vehicle_id, started_at, remark FROM trips WHERE ended_at IS NULL", ["trips(ended_at)"], ["trips(started_at)"]),
        ("desk", "SELECT i.id, i.invoice_no, i.memo FROM invoices i WHERE i.paid_at IS NULL AND i.amount > 4950", ["invoices(paid_at, amount)", "invoices(amount)"], ["invoices(status)"])]),
    ("count-through-join", [
        ("desk", "SELECT COUNT(*) FROM ticket_events e INNER JOIN tickets t ON t.id = e.ticket_id WHERE t.workspace_id = 340 AND t.state = 'open'", ["ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("shop", "SELECT SUM(i.qty * i.unit_price) AS sold FROM products p, order_items i WHERE i.product_id = p.id AND p.sku LIKE 'KIT-0000%'", ["order_items(product_id)", "order_items(product_id, qty, unit_price)"], ["order_items(qty)"])]),
    ("join-order-limit", [
        ("shop", "SELECT r.id, r.helpful, c.name FROM reviews r JOIN customers c ON c.id = r.customer_id ORDER BY r.helpful DESC, r.id DESC LIMIT 10", ["reviews(helpful)"], ["reviews(customer_id, helpful)"]),
        ("fleet", "SELECT s.id, s.cost, v.plate FROM service_logs s JOIN vehicles v ON v.id = s.vehicle_id ORDER BY s.cost DESC LIMIT 5", ["service_logs(cost)"], ["service_logs(vehicle_id, cost)"])]),
]

REWRITE = [
    ("arithmetic-on-join-key", [
        ("shop", "SELECT s.id, s.carrier, o.status, o.total FROM shipments s JOIN orders o ON o.id + 500000 = s.order_ref WHERE s.tracking_no = 'T000004321'",
         ["SELECT s.id, s.carrier, o.status, o.total FROM shipments s JOIN orders o ON o.id = s.order_ref - 500000 WHERE s.tracking_no = 'T000004321'"], ["orders(status)"]),
        ("desk", "SELECT i.invoice_no, t.subject FROM invoices i JOIN tickets t ON t.id - 1000 = i.id WHERE i.workspace_id = 88",
         ["SELECT i.invoice_no, t.subject FROM invoices i JOIN tickets t ON t.id = i.id + 1000 WHERE i.workspace_id = 88"], ["tickets(subject)"])]),
    ("date-format-month", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE DATE_FORMAT(created_at, '%Y-%m-%d') = '2026-05-09'",
         ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-05-09' AND created_at < '2026-05-10'"], ["orders(total)"]),
        ("clinic", "SELECT l.id, l.chart_no, l.value FROM lab_results l WHERE DATE_FORMAT(l.taken_at, '%Y%m') = '202503' AND l.flagged = 1",
         ["SELECT l.id, l.chart_no, l.value FROM lab_results l WHERE l.taken_at >= '2025-03-01' AND l.taken_at < '2025-04-01' AND l.flagged = 1"], ["lab_results(value)"])]),
    ("deferred-join-page", [
        ("desk", "SELECT id, title, body FROM articles ORDER BY published_at, id LIMIT 20 OFFSET 50000",
         ["SELECT a.id, a.title, a.body FROM articles a JOIN (SELECT id FROM articles ORDER BY published_at, id LIMIT 20 OFFSET 50000) k ON k.id = a.id ORDER BY a.published_at, a.id"], ["articles(title)"]),
        ("shop", "SELECT id, order_no, memo FROM orders ORDER BY created_at DESC, id DESC LIMIT 10 OFFSET 150000",
         ["SELECT o.id, o.order_no, o.memo FROM orders o JOIN (SELECT id FROM orders ORDER BY created_at DESC, id DESC LIMIT 10 OFFSET 150000) k ON k.id = o.id ORDER BY o.created_at DESC, o.id DESC"], ["orders(memo)"])]),
    ("concat-two-columns", [
        ("desk", "SELECT id, subject, opened_at FROM tickets WHERE CONCAT(workspace_id, ':', state) = '340:waiting'",
         ["SELECT id, subject, opened_at FROM tickets WHERE workspace_id = 340 AND state = 'waiting'"], ["tickets(state)"]),
        ("fleet", "SELECT t.id, t.distance_km FROM trips t WHERE CONCAT(t.driver_id, '/', DATE(t.started_at)) = '5150/2026-03-04' OR CONCAT(t.driver_id, '/', DATE(t.started_at)) = '5150/2026-04-09'",
         ["SELECT t.id, t.distance_km FROM trips t WHERE t.driver_id = 5150 AND (t.started_at >= '2026-03-04' AND t.started_at < '2026-03-05' OR t.started_at >= '2026-04-09' AND t.started_at < '2026-04-10')"], ["trips(distance_km)"])]),
    ("condition-inside-if", [
        ("shop", "SELECT id, order_no, status, total FROM orders WHERE IF(customer_id = 4321, 1, 0) = 1", ["SELECT id, order_no, status, total FROM orders WHERE customer_id = 4321"], ["orders(status)"]),
        ("clinic", "SELECT v.id, v.fee, v.outcome FROM visits v WHERE CASE WHEN v.patient_id = 9090 THEN 'mine' ELSE 'other' END = 'mine'", ["SELECT v.id, v.fee, v.outcome FROM visits v WHERE v.patient_id = 9090"], ["visits(fee)"])]),
    ("absolute-distance", [
        ("fleet", "SELECT id, vehicle_id, status FROM trips WHERE ABS(id - 150000) <= 20", ["SELECT id, vehicle_id, status FROM trips WHERE id BETWEEN 149980 AND 150020"], ["trips(status)"]),
        ("clinic", "SELECT p.id, p.name, p.birth_on FROM patients p WHERE ABS(DATEDIFF(p.birth_on, '1988-08-08')) <= 3", ["SELECT p.id, p.name, p.birth_on FROM patients p WHERE p.birth_on BETWEEN '1988-08-05' AND '1988-08-11'"], ["patients(name)"])]),
    ("having-without-group", [
        ("shop", "SELECT id, customer_id, total FROM orders HAVING customer_id = 4321", ["SELECT id, customer_id, total FROM orders WHERE customer_id = 4321"], ["orders(total)"]),
        ("desk", "SELECT t.id, t.workspace_id, t.state, t.priority FROM tickets t HAVING t.workspace_id = 340 AND t.state = 'waiting'", ["SELECT t.id, t.workspace_id, t.state, t.priority FROM tickets t WHERE t.workspace_id = 340 AND t.state = 'waiting'"], ["tickets(priority)"])]),
    ("extract-year-month", [
        ("clinic", "SELECT id, patient_id, fee FROM visits WHERE EXTRACT(YEAR_MONTH FROM visited_at) = 202502 AND outcome = 'transfer'",
         ["SELECT id, patient_id, fee FROM visits WHERE visited_at >= '2025-02-01' AND visited_at < '2025-03-01' AND outcome = 'transfer'"], ["visits(fee)"]),
        ("shop", "SELECT c.id, c.email FROM customers c WHERE TO_DAYS(c.signup_at) = TO_DAYS('2026-04-04')",
         ["SELECT c.id, c.email FROM customers c WHERE c.signup_at >= '2026-04-04' AND c.signup_at < '2026-04-05'"], ["customers(name)"])]),
]

NONE = [
    ("text-length-stats", [("desk", "SELECT AVG(LENGTH(body)) AS avg_len, MAX(LENGTH(body)) AS max_len FROM articles", [], []), ("fleet", "SELECT SUM(CHAR_LENGTH(note)) AS chars FROM service_logs", [], [])]),
    ("latest-by-primary", [("shop", "SELECT id, order_no, total FROM orders ORDER BY id DESC LIMIT 10", [], []), ("clinic", "SELECT * FROM visits ORDER BY id DESC LIMIT 50", [], [])]),
    ("modulo-sample", [("fleet", "SELECT id, vehicle_id, remark FROM trips WHERE MOD(id, 10) = 4", [], []), ("desk", "SELECT id, workspace_id, memo FROM invoices WHERE id % 7 = 3", [], [])]),
    ("substring-search", [("fleet", "SELECT id, vehicle_id, note FROM service_logs WHERE LOCATE('gearbox', note) > 0", [], []), ("shop", "SELECT id, product_id, body FROM reviews WHERE INSTR(body, 'refund') > 0", [], [])]),
    ("rank-everything", [("fleet", "SELECT id, vehicle_id, note, NTILE(4) OVER (ORDER BY cost) AS quarter FROM service_logs", [], []), ("clinic", "SELECT p.id, p.name, p.phone, p.region, RANK() OVER (ORDER BY p.birth_on DESC) AS young FROM patients p", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
