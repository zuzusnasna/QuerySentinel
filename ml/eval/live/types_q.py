"""PostgreSQL 문제의 두 번째 묶음. types_p.py에 없는 유형만 담고, 모두 봉인용으로 쓴다."""


def same(domain, query, old, new):
    """조건 하나만 바꾸면 되는 재작성 문제"""
    assert query.count(old) == 1, query
    return domain, query, [query.replace(old, new)], []


INDEX = [
    ("pgq-keyset-child", [
        ("pg_shop", "SELECT id, rating, body FROM reviews WHERE customer_id = 8080 AND id > 20000 ORDER BY id LIMIT 20", ["reviews(customer_id)", "reviews(customer_id, id)"], ["reviews(rating)"]),
        ("pg_desk", "SELECT id, kind, actor_id FROM ticket_events WHERE ticket_id = 77123 AND id < 390000 ORDER BY id DESC LIMIT 50", ["ticket_events(ticket_id)", "ticket_events(ticket_id, id)"], ["ticket_events(kind)"])]),
    ("pgq-nulls-last-top", [
        ("pg_desk", "SELECT id, subject, closed_at FROM tickets ORDER BY closed_at DESC NULLS LAST LIMIT 10", ["tickets(closed_at DESC NULLS LAST)"], ["tickets(state)"]),
        ("pg_shop", "SELECT id, tracking_no, delivered_at FROM shipments ORDER BY delivered_at DESC NULLS LAST LIMIT 25", ["shipments(delivered_at DESC NULLS LAST)"], ["shipments(carrier)"])]),
    ("pgq-left-join-count", [
        ("pg_desk", "SELECT t.id, t.subject, count(e.id) AS events FROM tickets t LEFT JOIN ticket_events e ON e.ticket_id = t.id WHERE t.workspace_id = 341 GROUP BY t.id, t.subject", ["ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("pg_clinic", "SELECT v.id, v.fee, coalesce(sum(p.dose), 0) AS dose FROM visits v LEFT JOIN prescriptions p ON p.visit_id = v.id WHERE v.patient_id = 777 GROUP BY v.id, v.fee", ["prescriptions(visit_id)", "prescriptions(visit_id, dose)"], ["prescriptions(dose)"])]),
    ("pgq-equality-and-not", [
        ("pg_clinic", "SELECT id, test_code, value FROM lab_results WHERE chart_no = 'P0005150' AND test_code <> 'LDL'", ["lab_results(chart_no)", "lab_results(chart_no, test_code)"], ["lab_results(test_code)"]),
        ("pg_desk", "SELECT id, subject, priority FROM tickets WHERE assignee_id = 1207 AND state NOT IN ('closed', 'spam')", ["tickets(assignee_id)", "tickets(assignee_id, state)"], ["tickets(priority)"])]),
    ("pgq-first-per-group", [
        ("pg_clinic", "SELECT visit_id, drug_code, days FROM (SELECT visit_id, drug_code, days, row_number() OVER (PARTITION BY visit_id ORDER BY issued_at DESC, id DESC) AS rn FROM prescriptions WHERE visit_id IN (90200, 15000, 210777)) x WHERE rn = 1", ["prescriptions(visit_id)"], ["prescriptions(days)"]),
        ("pg_shop", "SELECT customer_id, rating, helpful FROM (SELECT customer_id, rating, helpful, rank() OVER (PARTITION BY customer_id ORDER BY helpful DESC) AS place FROM reviews WHERE customer_id BETWEEN 500 AND 505) best WHERE place <= 2", ["reviews(customer_id)", "reviews(customer_id, helpful)"], ["reviews(rating)"])]),
    ("pgq-union-one-side", [
        ("pg_desk", "SELECT id, subject AS label FROM tickets WHERE requester_id = 1812 UNION ALL SELECT id, title FROM articles WHERE workspace_id = 12", ["tickets(requester_id)"], ["tickets(priority)"]),
        ("pg_shop", "SELECT product_id FROM reviews WHERE customer_id = 1977 EXCEPT SELECT i.product_id FROM order_items i JOIN orders o ON o.id = i.order_id WHERE o.customer_id = 1977", ["reviews(customer_id)", "reviews(customer_id, product_id)"], ["reviews(rating)"])]),
    ("pgq-select-exists", [
        ("pg_shop", "SELECT EXISTS (SELECT 1 FROM reviews WHERE customer_id = 999999) AS reviewed", ["reviews(customer_id)"], ["reviews(rating)"]),
        ("pg_fleet", "SELECT v.plate, EXISTS (SELECT 1 FROM service_logs s WHERE s.vehicle_id = v.id AND s.cost > 100000) AS costly FROM vehicles v WHERE v.depot_id = 9", ["service_logs(vehicle_id, cost)"], ["service_logs(vehicle_id)"])]),
    ("pgq-values-join", [
        ("pg_shop", "SELECT r.id, r.rating FROM (VALUES (501), (1977), (20417)) AS picked(cid) JOIN reviews r ON r.customer_id = picked.cid", ["reviews(customer_id)"], ["reviews(rating)"]),
        ("pg_fleet", "SELECT s.id, s.kind, s.cost FROM service_logs s JOIN unnest(ARRAY[11, 1200, 4800]) AS wanted(vid) ON wanted.vid = s.vehicle_id", ["service_logs(vehicle_id)"], ["service_logs(cost)"])]),
    ("pgq-high-amount", [
        ("pg_fleet", "SELECT id, vehicle_id, distance_km FROM trips WHERE distance_km >= (SELECT 0.999 * max(distance_km) FROM trips)", ["trips(distance_km)"], ["trips(status)"]),
        ("pg_shop", "SELECT id, product_id, helpful FROM reviews WHERE helpful > 298 ORDER BY helpful DESC", ["reviews(helpful)"], ["reviews(rating)"])]),
    ("pgq-two-parents", [
        ("pg_clinic", "SELECT p.name, l.test_code, l.value FROM patients p JOIN lab_results l ON l.chart_no = p.chart_no WHERE p.id IN (12, 5150, 40000)", ["lab_results(chart_no)"], ["lab_results(value)"]),
        ("pg_desk", "SELECT m.email, t.subject FROM members m JOIN tickets t ON t.assignee_id = m.id WHERE m.email = 'member321@corp.test'", ["tickets(assignee_id)"], ["tickets(state)"])]),
]

REWRITE = [
    ("pgq-cast-date-from", [
        same("pg_shop", "SELECT id, order_no, total FROM orders WHERE created_at::date >= '2026-12-11'", "created_at::date >=", "created_at >="),
        same("pg_clinic", "SELECT id, patient_id, fee FROM visits WHERE date(visited_at) = '2026-06-10' AND outcome IS NOT NULL", "date(visited_at) = '2026-06-10'", "visited_at >= '2026-06-10' AND visited_at < '2026-06-11'")]),
    ("pgq-to-char-from", [
        same("pg_shop", "SELECT id, email FROM customers WHERE to_char(signup_at, 'YYYY-MM-DD') > '2026-12-01'", "to_char(signup_at, 'YYYY-MM-DD') > '2026-12-01'", "signup_at >= '2026-12-02'"),
        same("pg_desk", "SELECT id, invoice_no FROM invoices WHERE to_char(issued_on, 'YYYY-MM') BETWEEN '2026-02' AND '2026-03'", "to_char(issued_on, 'YYYY-MM') BETWEEN '2026-02' AND '2026-03'", "issued_on >= '2026-02-01' AND issued_on < '2026-04-01'")]),
    ("pgq-date-trunc-week", [
        same("pg_desk", "SELECT id, subject, state FROM tickets WHERE date_trunc('week', opened_at) = '2026-05-18'", "date_trunc('week', opened_at) = '2026-05-18'", "opened_at >= '2026-05-18' AND opened_at < '2026-05-25'"),
        same("pg_clinic", "SELECT id, chart_no, value FROM lab_results WHERE date_trunc('day', taken_at) >= '2026-11-25'", "date_trunc('day', taken_at) >=", "taken_at >=")]),
    ("pgq-year-and-month", [
        same("pg_shop", "SELECT id, order_no, total FROM orders WHERE extract(year FROM created_at) = 2026 AND extract(month FROM created_at) = 5", "extract(year FROM created_at) = 2026 AND extract(month FROM created_at) = 5", "created_at >= '2026-05-01' AND created_at < '2026-06-01'"),
        same("pg_clinic", "SELECT id, name FROM patients WHERE date_part('year', birth_on) = 1975 AND date_part('month', birth_on) = 3", "date_part('year', birth_on) = 1975 AND date_part('month', birth_on) = 3", "birth_on >= '1975-03-01' AND birth_on < '1975-04-01'")]),
    ("pgq-constant-minus-key", [
        same("pg_shop", "SELECT id, order_no, total FROM orders WHERE 50000 - customer_id = 1234", "50000 - customer_id = 1234", "customer_id = 48766"),
        same("pg_desk", "SELECT id, title FROM articles WHERE workspace_id * 2 = 680", "workspace_id * 2 = 680", "workspace_id = 340")]),
    ("pgq-coalesce-key", [
        same("pg_shop", "SELECT id, order_no, status FROM orders WHERE COALESCE(customer_id, 0) = 4321", "COALESCE(customer_id, 0) = 4321", "customer_id = 4321"),
        same("pg_clinic", "SELECT id, visited_at, fee FROM visits WHERE COALESCE(patient_id, -1) IN (5150, 777)", "COALESCE(patient_id, -1) IN", "patient_id IN")]),
    ("pgq-case-as-filter", [
        same("pg_shop", "SELECT id, order_no, total FROM orders WHERE CASE WHEN customer_id = 4321 THEN 1 ELSE 0 END = 1", "CASE WHEN customer_id = 4321 THEN 1 ELSE 0 END = 1", "customer_id = 4321"),
        same("pg_fleet", "SELECT id, started_at, status FROM trips WHERE (CASE WHEN vehicle_id = 77 THEN 'mine' ELSE 'other' END) = 'mine'", "(CASE WHEN vehicle_id = 77 THEN 'mine' ELSE 'other' END) = 'mine'", "vehicle_id = 77")]),
    ("pgq-text-id-list", [
        same("pg_shop", "SELECT id, order_no, total FROM orders WHERE id::text IN ('15', '4300', '150001')", "id::text IN ('15', '4300', '150001')", "id IN (15, 4300, 150001)"),
        same("pg_fleet", "SELECT id, started_at, distance_km FROM trips WHERE vehicle_id::numeric = 1234", "vehicle_id::numeric", "vehicle_id")]),
    ("pgq-offset-zero-fence", [
        ("pg_shop", "SELECT x.id, x.total FROM (SELECT id, customer_id, total FROM orders OFFSET 0) x WHERE x.customer_id = 4321", ["SELECT id, total FROM orders WHERE customer_id = 4321"], []),
        ("pg_clinic", "SELECT x.id, x.fee FROM (SELECT id, patient_id, fee FROM visits OFFSET 0) x WHERE x.patient_id IN (5150, 777)", ["SELECT id, fee FROM visits WHERE patient_id IN (5150, 777)"], [])]),
    ("pgq-count-to-exist", [
        ("pg_shop", "SELECT c.id, c.email FROM customers c WHERE c.id <= 3000 AND (SELECT count(*) FROM order_items i JOIN orders o ON o.id = i.order_id WHERE o.customer_id = c.id) > 0", ["SELECT c.id, c.email FROM customers c WHERE c.id <= 3000 AND EXISTS (SELECT 1 FROM order_items i JOIN orders o ON o.id = i.order_id WHERE o.customer_id = c.id)"], []),
        ("pg_desk", "SELECT w.id, w.slug FROM workspaces w WHERE (SELECT count(*) FROM tickets t WHERE t.workspace_id = w.id) >= 1", ["SELECT w.id, w.slug FROM workspaces w WHERE EXISTS (SELECT 1 FROM tickets t WHERE t.workspace_id = w.id)"], [])]),
]

NONE = [
    ("pgq-column-against-column", [
        ("pg_shop", "SELECT id, order_no, memo FROM orders WHERE shipped_at > created_at + interval '3 days'", [], []),
        ("pg_desk", "SELECT id, subject, state FROM tickets WHERE closed_at - opened_at > interval '20 days'", [], [])]),
    ("pgq-computed-order", [
        ("pg_fleet", "SELECT id, vehicle_id, speed, fuel_pct, meta FROM pings ORDER BY speed * fuel_pct DESC, id LIMIT 20", [], []),
        ("pg_shop", "SELECT id, name, price, stock, attrs FROM products ORDER BY price * stock DESC, id LIMIT 10", [], [])]),
    ("pgq-median", [
        ("pg_shop", "SELECT id % 10 AS bucket, percentile_cont(0.5) WITHIN GROUP (ORDER BY length(memo)) AS median FROM orders GROUP BY 1", [], []),
        ("pg_clinic", "SELECT dept, avg(fee) AS fee, stddev(fee) AS spread, count(*) AS n FROM visits GROUP BY dept", [], [])]),
    ("pgq-md5-lookup", [
        ("pg_shop", "SELECT id, order_no, memo FROM orders WHERE md5(order_no) = '0cc175b9c0f1b6a831c399e269772661'", [], []),
        ("pg_desk", "SELECT id, email, bio FROM members WHERE reverse(email) LIKE 'tset.proc@%'", [], [])]),
    ("pgq-joined-text-search", [
        ("pg_shop", "SELECT id, name, email, phone FROM customers WHERE name || ' ' || email ILIKE '%zz9%'", [], []),
        ("pg_clinic", "SELECT id, name, phone, region FROM patients WHERE concat_ws(' ', name, phone) LIKE '%7777%'", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
