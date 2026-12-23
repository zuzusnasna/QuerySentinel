"""세 번째 봉인 세트의 유형. 형식은 types_a.py와 같고, 앞의 두 파일과 기존 86건에 없는 유형만 담는다."""

INDEX = [
    ("top-groups-by-count", [
        ("shop", "SELECT product_id, COUNT(*) AS sold FROM order_items GROUP BY product_id ORDER BY sold DESC LIMIT 10", ["order_items(product_id)"], ["order_items(qty)"]),
        ("clinic", "SELECT p.visit_id, COUNT(*) AS items FROM prescriptions p GROUP BY p.visit_id ORDER BY COUNT(*) DESC, p.visit_id LIMIT 5", ["prescriptions(visit_id)"], ["prescriptions(days)"])]),
    ("cte-then-join", [
        ("desk", "WITH picked AS (SELECT id, subject FROM tickets WHERE workspace_id = 777 AND state = 'open') SELECT picked.id, picked.subject, e.kind, e.created_at FROM picked JOIN ticket_events e ON e.ticket_id = picked.id",
         ["ticket_events(ticket_id)"], ["tickets(state)"]),
        ("shop", "WITH fresh AS (SELECT c.id, c.name FROM customers c WHERE c.signup_at >= '2026-11-29') SELECT f.name, r.rating, r.helpful FROM fresh f INNER JOIN reviews r ON r.customer_id = f.id WHERE r.rating <= 2",
         ["reviews(customer_id)", "reviews(customer_id, rating)"], ["reviews(rating)"])]),
    ("child-count-column", [
        ("clinic", "SELECT v.id, v.fee, (SELECT COUNT(*) FROM prescriptions p WHERE p.visit_id = v.id) AS items FROM visits v WHERE v.patient_id = 4242", ["prescriptions(visit_id)"], ["visits(patient_id, fee)"]),
        ("shop", "SELECT c.id, c.email, (SELECT SUM(r.helpful) FROM reviews r WHERE r.customer_id = c.id) AS thanks FROM customers c WHERE c.signup_at >= '2026-11-30' AND c.tier = 'vip'",
         ["reviews(customer_id)", "reviews(customer_id, helpful)"], ["customers(tier)"])]),
    ("equals-overall-max", [
        ("fleet", "SELECT id, vehicle_id, cost, note FROM service_logs WHERE cost = (SELECT MAX(cost) FROM service_logs)", ["service_logs(cost)"], ["service_logs(vehicle_id)"]),
        ("clinic", "SELECT l.id, l.chart_no, l.value FROM lab_results l WHERE l.value = (SELECT MIN(m.value) FROM lab_results m)", ["lab_results(value)"], ["lab_results(chart_no, test_code)"])]),
    ("children-of-parent", [
        ("desk", "SELECT id, subject, state FROM tickets WHERE parent_id = 1500", ["tickets(parent_id)"], ["tickets(state)"]),
        ("fleet", "SELECT t.id, t.status, t.remark FROM trips t WHERE t.parent_trip_id IN (SELECT p.id FROM trips p WHERE p.driver_id = 612)", ["trips(parent_trip_id)"], ["trips(status)"])]),
    ("group-concat-list", [
        ("desk", "SELECT ticket_id, GROUP_CONCAT(kind ORDER BY created_at) AS trail FROM ticket_events WHERE ticket_id IN (15, 300, 4501) GROUP BY ticket_id", ["ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("shop", "SELECT i.product_id, GROUP_CONCAT(DISTINCT i.qty) AS sizes, SUM(i.qty) AS total FROM order_items i WHERE i.product_id BETWEEN 700 AND 705 GROUP BY i.product_id", ["order_items(product_id)", "order_items(product_id, qty)"], ["order_items(qty)"])]),
    ("window-total-one-group", [
        ("fleet", "SELECT id, serviced_on, cost, SUM(cost) OVER (PARTITION BY vehicle_id) AS vehicle_total FROM service_logs WHERE vehicle_id = 1234", ["service_logs(vehicle_id)"], ["service_logs(serviced_on)"]),
        ("clinic", "SELECT l.id, l.value, AVG(l.value) OVER (PARTITION BY l.test_code) AS usual FROM lab_results l WHERE l.chart_no = 'P0003210'", ["lab_results(chart_no)", "lab_results(chart_no, test_code)"], ["lab_results(test_code)"])]),
    ("all-comparison", [
        ("fleet", "SELECT s.id, s.kind, s.cost FROM service_logs s WHERE s.vehicle_id = 88 AND s.cost >= ALL (SELECT x.cost FROM service_logs x WHERE x.vehicle_id = 88)", ["service_logs(vehicle_id)", "service_logs(vehicle_id, cost)"], ["service_logs(serviced_on)"]),
        ("shop", "SELECT id, rating, helpful FROM reviews WHERE customer_id = 5120 AND helpful >= ANY (SELECT helpful FROM reviews WHERE customer_id = 5121)", ["reviews(customer_id)", "reviews(customer_id, helpful)"], ["reviews(rating)"])]),
    ("not-in-list-rare", [
        ("fleet", "SELECT id, vehicle_id, recorded_at, speed FROM pings WHERE event_type NOT IN ('move', 'stop', 'idle')", ["pings(event_type)"], ["pings(speed)"]),
        ("shop", "SELECT o.id, o.order_no, o.memo FROM orders o WHERE o.status NOT IN ('paid', 'shipped', 'cancelled')", ["orders(status)"], ["orders(total)"])]),
    ("boolean-column", [
        ("clinic", "SELECT id, chart_no, test_code, value FROM lab_results WHERE flagged", ["lab_results(flagged)"], ["lab_results(value)"]),
        ("clinic", "SELECT l.staff_no, COUNT(*) AS alarms FROM lab_results l WHERE l.flagged AND l.test_code = 'CRP' GROUP BY l.staff_no",
         ["lab_results(test_code, flagged)", "lab_results(test_code, flagged, staff_no)"], ["lab_results(staff_no)"])]),
    ("using-join", [
        ("fleet", "SELECT s.id, s.kind, p.recorded_at, p.speed FROM service_logs s JOIN pings p USING (vehicle_id) WHERE s.next_due_on = '2026-05-05' AND s.kind = 'wash'", ["pings(vehicle_id)"], ["pings(speed)"]),
        ("shop", "SELECT r.id, r.rating, i.qty FROM reviews r JOIN order_items i USING (product_id) WHERE r.product_id = 777", ["order_items(product_id)"], ["reviews(rating)"])]),
    ("join-after-parent-time", [
        ("shop", "SELECT c.id, c.name, r.id AS review_id, r.rating FROM customers c JOIN reviews r ON r.customer_id = c.id AND r.created_at < c.signup_at + INTERVAL 7 DAY WHERE c.signup_at BETWEEN '2026-07-01' AND '2026-07-03'",
         ["reviews(customer_id)", "reviews(customer_id, created_at)"], ["reviews(created_at)"]),
        ("desk", "SELECT t.id, e.kind, e.created_at FROM tickets t JOIN ticket_events e ON e.ticket_id = t.id AND e.created_at > t.closed_at WHERE t.workspace_id = 640",
         ["ticket_events(ticket_id)", "ticket_events(ticket_id, created_at)"], ["ticket_events(created_at)"])]),
    ("group-with-rollup", [
        ("fleet", "SELECT event_type, COUNT(*) AS n FROM pings GROUP BY event_type WITH ROLLUP", ["pings(event_type)"], ["pings(speed)"]),
        ("desk", "SELECT i.status, SUM(i.amount) AS billed FROM invoices i GROUP BY i.status WITH ROLLUP", ["invoices(status, amount)"], ["invoices(amount)"])]),
    ("nested-in", [
        ("desk", "SELECT id, kind, created_at FROM ticket_events WHERE ticket_id IN (SELECT id FROM tickets WHERE state = 'open' AND workspace_id IN (SELECT id FROM workspaces WHERE slug = 'team-00456'))", ["ticket_events(ticket_id)"], ["workspaces(plan)"]),
        ("clinic", "SELECT p.id, p.drug_code, p.dose FROM prescriptions p WHERE p.visit_id IN (SELECT v.id FROM visits v WHERE v.patient_id IN (SELECT x.id FROM patients x WHERE x.birth_on = '1990-05-05'))", ["prescriptions(visit_id)"], ["patients(region)"])]),
]

REWRITE = [
    ("to-days-compare", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE TO_DAYS(created_at) = TO_DAYS('2026-08-14')", ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-08-14' AND created_at < '2026-08-15'"], ["orders(total)"]),
        ("desk", "SELECT t.id, t.subject FROM tickets t WHERE TO_DAYS(t.opened_at) >= TO_DAYS('2026-12-10')", ["SELECT t.id, t.subject FROM tickets t WHERE t.opened_at >= '2026-12-10'"], ["tickets(subject)"])]),
    ("like-on-datetime", [
        ("shop", "SELECT id, order_no, status FROM orders WHERE created_at LIKE '2026-03-17%'", ["SELECT id, order_no, status FROM orders WHERE created_at >= '2026-03-17' AND created_at < '2026-03-18'"], ["orders(status)"]),
        ("fleet", "SELECT p.id, p.vehicle_id, p.speed FROM pings p WHERE p.recorded_at LIKE '2026-07-04 13:%'", ["SELECT p.id, p.vehicle_id, p.speed FROM pings p WHERE p.recorded_at >= '2026-07-04 13:00:00' AND p.recorded_at < '2026-07-04 14:00:00'"], ["pings(speed)"])]),
    ("global-row-number", [
        ("shop", "SELECT x.id, x.order_no, x.created_at FROM (SELECT o.id, o.order_no, o.created_at, ROW_NUMBER() OVER (ORDER BY o.created_at DESC) AS rn FROM orders o) x WHERE x.rn <= 10 ORDER BY x.created_at DESC",
         ["SELECT o.id, o.order_no, o.created_at FROM orders o ORDER BY o.created_at DESC LIMIT 10"], ["orders(order_no)"]),
        ("clinic", "SELECT z.id, z.test_code, z.value FROM (SELECT id, test_code, value, taken_at, ROW_NUMBER() OVER (ORDER BY taken_at DESC, id DESC) AS pos FROM lab_results) z WHERE z.pos <= 25",
         ["SELECT id, test_code, value FROM lab_results ORDER BY taken_at DESC, id DESC LIMIT 25"], ["lab_results(value)"])]),
    ("date-in-list", [
        ("desk", "SELECT id, subject, state FROM tickets WHERE DATE(opened_at) IN ('2026-04-01', '2026-04-15')",
         ["SELECT id, subject, state FROM tickets WHERE (opened_at >= '2026-04-01' AND opened_at < '2026-04-02') OR (opened_at >= '2026-04-15' AND opened_at < '2026-04-16')"], ["tickets(state)"]),
        ("clinic", "SELECT v.id, v.fee, v.note FROM visits v WHERE DATE(v.visited_at) IN ('2025-12-24', '2025-12-25', '2025-12-31')",
         ["SELECT v.id, v.fee, v.note FROM visits v WHERE (v.visited_at >= '2025-12-24' AND v.visited_at < '2025-12-26') OR (v.visited_at >= '2025-12-31' AND v.visited_at < '2026-01-01')"], ["visits(fee)"])]),
    ("timestamp-difference", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE TIMESTAMPDIFF(HOUR, created_at, '2026-12-13 08:00:00') < 48", ["SELECT id, order_no, total FROM orders WHERE created_at > '2026-12-13 08:00:00' - INTERVAL 48 HOUR"], ["orders(total)"]),
        ("fleet", "SELECT p.id, p.speed FROM pings p WHERE TIMESTAMPDIFF(MINUTE, '2026-12-01 00:00:00', p.recorded_at) >= 10", ["SELECT p.id, p.speed FROM pings p WHERE p.recorded_at >= '2026-12-01 00:00:00' + INTERVAL 10 MINUTE"], ["pings(speed)"])]),
    ("anchored-regex", [
        ("shop", "SELECT id, sku, name, price FROM products WHERE sku REGEXP '^KIT-0012'", ["SELECT id, sku, name, price FROM products WHERE sku LIKE 'KIT-0012%'"], ["products(name)"]),
        ("clinic", "SELECT p.id, p.visit_id, p.dose FROM prescriptions p WHERE p.drug_code RLIKE '^D001'", ["SELECT p.id, p.visit_id, p.dose FROM prescriptions p WHERE p.drug_code LIKE 'D001%'"], ["prescriptions(dose)"])]),
    ("find-in-set", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE FIND_IN_SET(customer_id, '120,4501,33210')", ["SELECT id, order_no, total FROM orders WHERE customer_id IN (120, 4501, 33210)"], ["orders(total)"]),
        ("clinic", "SELECT v.id, v.visited_at, v.fee FROM visits v WHERE FIND_IN_SET(v.patient_id, '9,1010,20202') > 0", ["SELECT v.id, v.visited_at, v.fee FROM visits v WHERE v.patient_id IN (9, 1010, 20202)"], ["visits(fee)"])]),
]

NONE = [
    ("text-length-histogram", [
        ("shop", "SELECT FLOOR(LENGTH(body) / 50) AS bucket, COUNT(*) AS n FROM reviews GROUP BY FLOOR(LENGTH(body) / 50)", [], []),
        ("desk", "SELECT LENGTH(a.body) DIV 100 AS size, COUNT(*) AS n FROM articles a GROUP BY LENGTH(a.body) DIV 100", [], [])]),
    ("sounds-like", [
        ("fleet", "SELECT id, name, license_no, team_id FROM drivers WHERE SOUNDEX(name) = SOUNDEX('Driwer 12')", [], []),
        ("clinic", "SELECT p.id, p.chart_no, p.phone FROM patients p WHERE p.name SOUNDS LIKE 'Pashent 7'", [], [])]),
    ("suffix-match", [
        ("shop", "SELECT id, carrier, status, tracking_no FROM shipments WHERE RIGHT(tracking_no, 4) = '0042'", [], []),
        ("desk", "SELECT m.id, m.email, m.role, m.bio FROM members m WHERE SUBSTRING_INDEX(m.email, '@', -1) = 'other.test'", [], [])]),
    ("product-of-columns", [
        ("shop", "SELECT id, order_id, product_id, qty, unit_price FROM order_items WHERE qty * unit_price > 4480", [], []),
        ("clinic", "SELECT p.id, p.visit_id, p.drug_code FROM prescriptions p WHERE p.dose * p.days >= 44000", [], [])]),
    ("fast-unique-join", [
        ("shop", "SELECT o.order_no, o.total, c.name FROM orders o JOIN customers c ON c.id = o.customer_id WHERE o.order_no = '612345'", [], []),
        ("desk", "SELECT i.invoice_no, i.amount, w.slug, w.plan FROM invoices i INNER JOIN workspaces w ON w.id = i.workspace_id WHERE i.invoice_no = 'INV00054321'", [], [])]),
    ("first-rows-no-order", [
        ("fleet", "SELECT id, vehicle_id, note FROM service_logs LIMIT 100", [], []),
        ("clinic", "SELECT v.id, v.patient_id, v.note FROM visits v LIMIT 500", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
