"""네 번째 봉인 세트의 유형. 형식은 types_a.py와 같고, 앞의 세 파일과 기존 86건에 없는 유형만 담는다."""

INDEX = [
    ("left-join-extra-condition", [
        ("desk", "SELECT t.id, t.subject, e.created_at AS escalated_at FROM tickets t LEFT JOIN ticket_events e ON e.ticket_id = t.id AND e.kind = 'escalate' WHERE t.workspace_id = 431", ["ticket_events(ticket_id)", "ticket_events(ticket_id, kind)"], ["ticket_events(created_at)"]),
        ("clinic", "SELECT v.id, v.visited_at, p.drug_code FROM visits v LEFT OUTER JOIN prescriptions p ON p.visit_id = v.id AND p.days > 80 WHERE v.patient_id IN (77, 1500)", ["prescriptions(visit_id)", "prescriptions(visit_id, days)"], ["prescriptions(days)"])]),
    ("number-range", [
        ("shop", "SELECT id, order_no, customer_id, total FROM orders WHERE total BETWEEN 900.00 AND 904.99", ["orders(total)"], ["orders(memo)"]),
        ("fleet", "SELECT t.id, t.vehicle_id, t.distance_km FROM trips t WHERE t.distance_km > 995", ["trips(distance_km)"], ["trips(status)"])]),
    ("having-count", [
        ("shop", "SELECT customer_id, COUNT(*) AS n FROM reviews GROUP BY customer_id HAVING COUNT(*) >= 9", ["reviews(customer_id)"], ["reviews(rating)"]),
        ("desk", "SELECT e.ticket_id FROM ticket_events e GROUP BY e.ticket_id HAVING COUNT(*) > 8", ["ticket_events(ticket_id)"], ["ticket_events(created_at)"])]),
    ("derived-distinct-count", [
        ("shop", "SELECT COUNT(*) FROM (SELECT DISTINCT product_id FROM order_items) sold", ["order_items(product_id)"], ["order_items(qty)"]),
        ("fleet", "SELECT COUNT(*) AS serviced FROM (SELECT s.vehicle_id FROM service_logs s GROUP BY s.vehicle_id) x", ["service_logs(vehicle_id)"], ["service_logs(cost)"])]),
    ("string-between", [
        ("fleet", "SELECT id, name, license_no FROM drivers WHERE license_no BETWEEN 'L00001000' AND 'L00001040'", ["drivers(license_no)"], ["drivers(name)"]),
        ("clinic", "SELECT l.id, l.test_code, l.value FROM lab_results l WHERE l.chart_no >= 'P0059900' AND l.chart_no < 'P0060000'", ["lab_results(chart_no)"], ["lab_results(value)"])]),
    ("exists-and-not-exists", [
        ("shop", "SELECT c.id, c.email FROM customers c WHERE c.signup_at >= '2026-11-20' AND EXISTS (SELECT 1 FROM reviews r WHERE r.customer_id = c.id) AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id)", ["reviews(customer_id)"], ["reviews(created_at)"]),
        ("desk", "SELECT m.id, m.email FROM members m WHERE m.workspace_id = 900 AND EXISTS (SELECT 1 FROM ticket_events e WHERE e.actor_id = m.id) AND NOT EXISTS (SELECT 1 FROM tickets t WHERE t.requester_id = m.id)", ["tickets(requester_id)"], ["tickets(closed_at)"])]),
    ("join-charset-mismatch", [
        ("clinic", "SELECT p.name, l.test_code, l.value FROM patients p JOIN lab_results l ON l.chart_no = p.chart_no WHERE p.birth_on BETWEEN '1980-03-01' AND '1980-03-20'", ["lab_results(chart_no)"], ["lab_results(test_code)"]),
        ("clinic", "SELECT p.id, (SELECT COUNT(*) FROM lab_results l WHERE l.chart_no = p.chart_no AND l.flagged = 1) AS alarms FROM patients p WHERE p.chart_no = 'P0012345'", ["lab_results(chart_no)", "lab_results(chart_no, flagged)"], ["patients(region)"])]),
    ("left-join-count", [
        ("desk", "SELECT m.id, m.email, COUNT(t.id) AS requested FROM members m LEFT JOIN tickets t ON t.requester_id = m.id WHERE m.workspace_id = 700 GROUP BY m.id, m.email", ["tickets(requester_id)"], ["tickets(priority)"]),
        ("fleet", "SELECT v.id, v.plate, COUNT(s.id) AS services, MAX(s.serviced_on) AS last_service FROM vehicles v LEFT JOIN service_logs s ON s.vehicle_id = v.id WHERE v.depot_id = 17 GROUP BY v.id, v.plate", ["service_logs(vehicle_id)", "service_logs(vehicle_id, serviced_on)"], ["service_logs(serviced_on)"])]),
    ("duplicate-finder", [
        ("fleet", "SELECT vehicle_id, serviced_on, COUNT(*) AS copies FROM service_logs GROUP BY vehicle_id, serviced_on HAVING COUNT(*) > 1", ["service_logs(vehicle_id, serviced_on)", "service_logs(serviced_on, vehicle_id)"], ["service_logs(cost)"]),
        ("clinic", "SELECT p.visit_id, p.drug_code, COUNT(*) AS n FROM prescriptions p GROUP BY p.visit_id, p.drug_code HAVING n > 1", ["prescriptions(visit_id, drug_code)", "prescriptions(drug_code, visit_id)"], ["prescriptions(dose)"])]),
    ("null-safe-equals", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE coupon_code <=> 'C120'", ["orders(coupon_code)"], ["orders(total)"]),
        ("desk", "SELECT t.id, t.subject, t.state FROM tickets t WHERE t.assignee_id <=> 4242", ["tickets(assignee_id)"], ["tickets(subject)"])]),
    ("latest-window", [
        ("desk", "SELECT id, ticket_id, kind FROM ticket_events WHERE created_at >= (SELECT MAX(created_at) - INTERVAL 1 HOUR FROM ticket_events)", ["ticket_events(created_at)"], ["ticket_events(kind)"]),
        ("shop", "SELECT r.id, r.product_id, r.rating FROM reviews r WHERE r.created_at > (SELECT MAX(x.created_at) FROM reviews x) - INTERVAL 1 DAY", ["reviews(created_at)"], ["reviews(rating)"])]),
    ("events-during-row", [
        ("fleet", "SELECT t.id, p.recorded_at, p.speed FROM trips t JOIN pings p ON p.vehicle_id = t.vehicle_id AND p.recorded_at BETWEEN t.started_at AND t.ended_at WHERE t.driver_id = 1201", ["pings(vehicle_id, recorded_at)"], ["pings(speed)"]),
        ("clinic", "SELECT v.id, p.drug_code, p.issued_at FROM visits v JOIN prescriptions p ON p.visit_id = v.id AND p.issued_at BETWEEN v.visited_at AND v.visited_at + INTERVAL 30 DAY WHERE v.doctor_id = 45", ["prescriptions(visit_id)", "prescriptions(visit_id, issued_at)"], ["prescriptions(days)"])]),
    ("intersect-sets", [
        ("shop", "SELECT customer_id FROM orders WHERE created_at >= '2026-12-12' INTERSECT SELECT customer_id FROM reviews WHERE helpful = 299", ["reviews(helpful)", "reviews(helpful, customer_id)"], ["reviews(rating)"]),
        ("desk", "SELECT i.workspace_id FROM invoices i WHERE i.status = 'disputed' INTERSECT SELECT a.workspace_id FROM articles a WHERE a.published_at >= '2026-11-25'", ["invoices(status)", "invoices(status, workspace_id)"], ["invoices(amount)"])]),
    ("null-and-equality", [
        ("fleet", "SELECT id, vehicle_id, started_at FROM trips WHERE ended_at IS NULL AND status = 'late'", ["trips(ended_at)", "trips(status, ended_at)", "trips(ended_at, status)"], ["trips(status)"]),
        ("desk", "SELECT i.id, i.invoice_no, i.amount FROM invoices i WHERE i.paid_at IS NULL AND i.status = 'disputed'", ["invoices(status)", "invoices(status, paid_at)"], ["invoices(amount)"])]),
]

REWRITE = [
    ("quarter-of-year", [
        ("desk", "SELECT COUNT(*) AS n FROM invoices WHERE YEAR(issued_on) = 2025 AND QUARTER(issued_on) = 1", ["SELECT COUNT(*) AS n FROM invoices WHERE issued_on >= '2025-01-01' AND issued_on < '2025-04-01'"], ["invoices(amount)"]),
        ("clinic", "SELECT v.doctor_id, COUNT(*) AS n FROM visits v WHERE QUARTER(v.visited_at) = 4 AND YEAR(v.visited_at) = 2025 GROUP BY v.doctor_id", ["SELECT v.doctor_id, COUNT(*) AS n FROM visits v WHERE v.visited_at >= '2025-10-01' AND v.visited_at < '2026-01-01' GROUP BY v.doctor_id"], ["visits(fee)"])]),
    ("last-day-of-month", [
        ("desk", "SELECT id, workspace_id, amount FROM invoices WHERE LAST_DAY(issued_on) = '2026-06-30'", ["SELECT id, workspace_id, amount FROM invoices WHERE issued_on >= '2026-06-01' AND issued_on < '2026-07-01'"], ["invoices(amount)"]),
        ("fleet", "SELECT d.id, d.name, d.team_id FROM drivers d WHERE LAST_DAY(d.hired_on) = '2020-02-29'", ["SELECT d.id, d.name, d.team_id FROM drivers d WHERE d.hired_on BETWEEN '2020-02-01' AND '2020-02-29'"], ["drivers(team_id)"])]),
    ("date-between", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE DATE(created_at) BETWEEN '2026-05-01' AND '2026-05-03'", ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-05-01' AND created_at < '2026-05-04'"], ["orders(total)"]),
        ("clinic", "SELECT v.id, v.fee, v.outcome FROM visits v WHERE DATE(v.visited_at) BETWEEN '2026-03-14' AND '2026-03-15'", ["SELECT v.id, v.fee, v.outcome FROM visits v WHERE v.visited_at >= '2026-03-14' AND v.visited_at < '2026-03-16'"], ["visits(fee)"])]),
    ("comparison-is-true", [
        ("shop", "SELECT id, order_no, total FROM orders WHERE (customer_id = 4321) = 1", ["SELECT id, order_no, total FROM orders WHERE customer_id = 4321"], ["orders(total)"]),
        ("fleet", "SELECT p.id, p.vehicle_id, p.speed FROM pings p WHERE (p.recorded_at >= '2026-12-03') IS TRUE", ["SELECT p.id, p.vehicle_id, p.speed FROM pings p WHERE p.recorded_at >= '2026-12-03'"], ["pings(speed)"])]),
    ("sort-by-date-function", [
        ("shop", "SELECT id, order_no, memo FROM orders ORDER BY DATE(created_at) DESC, created_at DESC LIMIT 20", ["SELECT id, order_no, memo FROM orders ORDER BY created_at DESC LIMIT 20"], ["orders(order_no)"]),
        ("desk", "SELECT t.id, t.subject, t.opened_at FROM tickets t ORDER BY UNIX_TIMESTAMP(t.opened_at) DESC LIMIT 30", ["SELECT t.id, t.subject, t.opened_at FROM tickets t ORDER BY t.opened_at DESC LIMIT 30"], ["tickets(subject)"])]),
    ("cut-datetime-text", [
        ("clinic", "SELECT id, chart_no, test_code, value FROM lab_results WHERE LEFT(taken_at, 10) = '2026-02-14'", ["SELECT id, chart_no, test_code, value FROM lab_results WHERE taken_at >= '2026-02-14' AND taken_at < '2026-02-15'"], ["lab_results(value)"]),
        ("desk", "SELECT t.id, t.subject, t.state FROM tickets t WHERE SUBSTRING(t.opened_at, 1, 13) = '2026-08-09 17'", ["SELECT t.id, t.subject, t.state FROM tickets t WHERE t.opened_at >= '2026-08-09 17:00:00' AND t.opened_at < '2026-08-09 18:00:00'"], ["tickets(state)"])]),
    ("epoch-difference", [
        ("shop", "SELECT id, order_no, status FROM orders WHERE UNIX_TIMESTAMP('2026-12-13 08:00:00') - UNIX_TIMESTAMP(created_at) < 7200", ["SELECT id, order_no, status FROM orders WHERE created_at > '2026-12-13 08:00:00' - INTERVAL 7200 SECOND"], ["orders(status)"]),
        ("fleet", "SELECT p.id, p.fuel_pct FROM pings p WHERE UNIX_TIMESTAMP(p.recorded_at) - UNIX_TIMESTAMP('2026-12-01 00:00:00') >= 3600", ["SELECT p.id, p.fuel_pct FROM pings p WHERE p.recorded_at >= '2026-12-01 00:00:00' + INTERVAL 3600 SECOND"], ["pings(fuel_pct)"])]),
]

NONE = [
    ("hour-of-day", [
        ("fleet", "SELECT id, vehicle_id, speed, meta FROM pings WHERE HOUR(recorded_at) = 3", [], []),
        ("shop", "SELECT o.id, o.order_no, o.memo FROM orders o WHERE HOUR(o.shipped_at) BETWEEN 2 AND 4", [], [])]),
    ("strip-dashes", [
        ("shop", "SELECT id, email, name FROM customers WHERE REPLACE(phone, '-', '') = '01000121345'", [], []),
        ("clinic", "SELECT p.id, p.name, p.region FROM patients p WHERE REPLACE(p.phone, '-', '') LIKE '%0420777'", [], [])]),
    ("birthday", [
        ("clinic", "SELECT id, name, phone, birth_on FROM patients WHERE MONTH(birth_on) = 5 AND DAY(birth_on) = 5", [], []),
        ("fleet", "SELECT d.id, d.name, d.team_id FROM drivers d WHERE DATE_FORMAT(d.hired_on, '%m-%d') = '12-24'", [], [])]),
    ("bit-flag", [
        ("shop", "SELECT id, sku, name, stock FROM products WHERE stock & 448 = 448", [], []),
        ("desk", "SELECT a.id, a.title, a.views FROM articles a WHERE (a.views >> 3) & 63 = 63", [], [])]),
    ("not-equal-most", [
        ("shop", "SELECT id, order_no, customer_id, total, memo FROM orders WHERE status <> 'hold'", [], []),
        ("desk", "SELECT e.id, e.ticket_id, e.kind, e.payload FROM ticket_events e WHERE e.kind != 'escalate'", [], [])]),
    ("max-of-primary-key", [
        ("fleet", "SELECT MAX(id) FROM pings", [], []),
        ("clinic", "SELECT MIN(v.id) AS first_id, MAX(v.id) AS last_id FROM visits v", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
