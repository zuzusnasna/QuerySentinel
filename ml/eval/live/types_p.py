"""PostgreSQL 문제의 유형. 형식은 types_a.py와 같다. PostgreSQL에만 있는 문법과, MySQL과 옵티마이저가 다르게 움직이는 유형을 담는다."""

INDEX = [
    ("pg-newest-of-one", [
        ("pg_desk", "SELECT id, subject, opened_at FROM tickets WHERE requester_id = 812 ORDER BY opened_at DESC LIMIT 5", ["tickets(requester_id, opened_at)", "tickets(requester_id)"], ["tickets(state)"]),
        ("pg_fleet", "SELECT id, recorded_at, speed FROM pings WHERE vehicle_id = 4100 ORDER BY recorded_at DESC LIMIT 10", ["pings(vehicle_id, recorded_at)", "pings(vehicle_id)"], ["pings(speed)"])]),
    ("pg-distinct-on", [
        ("pg_desk", "SELECT DISTINCT ON (ticket_id) ticket_id, kind, created_at FROM ticket_events WHERE ticket_id IN (15, 300, 4501) ORDER BY ticket_id, created_at DESC", ["ticket_events(ticket_id, created_at)", "ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("pg_clinic", "SELECT DISTINCT ON (visit_id) visit_id, drug_code, days FROM prescriptions WHERE visit_id BETWEEN 90200 AND 90215 ORDER BY visit_id, issued_at DESC, id", ["prescriptions(visit_id, issued_at)", "prescriptions(visit_id)"], ["prescriptions(days)"])]),
    ("pg-boolean-flag", [
        ("pg_clinic", "SELECT id, chart_no, test_code, value FROM lab_results WHERE flagged", ["lab_results(flagged)"], ["lab_results(value)"]),
        ("pg_clinic", "SELECT count(*), avg(value) FROM lab_results WHERE flagged IS TRUE AND test_code = 'LDL'", ["lab_results(flagged, test_code)", "lab_results(flagged)"], ["lab_results(value)"])]),
    ("pg-aggregate-filter", [
        ("pg_fleet", "SELECT count(*) FILTER (WHERE event_type = 'stop') AS stops, avg(speed) AS avg_speed FROM pings WHERE vehicle_id = 77", ["pings(vehicle_id)", "pings(vehicle_id, event_type, speed)"], ["pings(event_type)"]),
        ("pg_shop", "SELECT count(*) FILTER (WHERE r.rating = 1) AS bad, count(*) AS total FROM reviews r WHERE r.customer_id = 20417", ["reviews(customer_id)", "reviews(customer_id, rating)"], ["reviews(rating)"])]),
    ("pg-lateral-latest", [
        ("pg_fleet", "SELECT v.id, v.plate, p.speed FROM vehicles v CROSS JOIN LATERAL (SELECT x.speed FROM pings x WHERE x.vehicle_id = v.id ORDER BY x.recorded_at DESC LIMIT 1) p WHERE v.depot_id = 7 AND v.model = 'van-s'", ["pings(vehicle_id, recorded_at)"], ["pings(speed)"]),
        ("pg_shop", "SELECT c.id, c.email, r.rating, r.created_at FROM customers c LEFT JOIN LATERAL (SELECT rating, created_at FROM reviews WHERE customer_id = c.id ORDER BY created_at DESC LIMIT 2) r ON true WHERE c.signup_at >= '2026-11-29'", ["reviews(customer_id, created_at)", "reviews(customer_id)"], ["reviews(rating)"])]),
    ("pg-jsonb-after-equality", [
        ("pg_fleet", "SELECT id, recorded_at, speed FROM pings WHERE vehicle_id = 615 AND meta->>'src' = 'cell'", ["pings(vehicle_id)"], ["pings(speed)"]),
        ("pg_desk", "SELECT e.id, e.kind, e.created_at FROM ticket_events e WHERE e.ticket_id = 77123 AND e.payload @> '{\"source\": \"api\"}'", ["ticket_events(ticket_id)"], ["ticket_events(kind)"])]),
    ("pg-equals-any", [
        ("pg_desk", "SELECT id, ticket_id, kind FROM ticket_events WHERE ticket_id = ANY (ARRAY[15, 300, 4501])", ["ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("pg_shop", "SELECT id, order_id, qty FROM order_items WHERE product_id = ANY (ARRAY[812, 9034, 15500, 30001]) AND qty >= 4", ["order_items(product_id)", "order_items(product_id, qty)"], ["order_items(qty)"])]),
    ("pg-exists-child", [
        ("pg_clinic", "SELECT v.id, v.visited_at FROM visits v WHERE v.patient_id BETWEEN 5000 AND 5005 AND EXISTS (SELECT 1 FROM prescriptions p WHERE p.visit_id = v.id)", ["prescriptions(visit_id)"], ["prescriptions(dose)"]),
        ("pg_shop", "SELECT o.id, o.order_no FROM orders o WHERE o.customer_id = 31007 AND NOT EXISTS (SELECT 1 FROM shipments s WHERE s.order_ref = o.id + 500000)", ["shipments(order_ref)"], ["shipments(carrier)"])]),
    ("pg-child-join", [
        ("pg_desk", "SELECT t.subject, e.kind, e.created_at FROM tickets t JOIN ticket_events e ON e.ticket_id = t.id WHERE t.workspace_id = 340 AND t.state = 'open'", ["ticket_events(ticket_id)"], ["ticket_events(kind)"]),
        ("pg_shop", "SELECT p.sku, sum(i.qty) AS sold FROM products p JOIN order_items i ON i.product_id = p.id WHERE p.sku IN ('BAG-000012', 'TOY-000345', 'CAP-000077', 'PEN-020001', 'MUG-001234') GROUP BY p.sku", ["order_items(product_id)", "order_items(product_id, qty)"], ["order_items(qty)"])]),
    ("pg-rare-value", [
        ("pg_shop", "SELECT id, order_no, customer_id, memo FROM orders WHERE status = 'hold'", ["orders(status)"], ["orders(total)"]),
        ("pg_desk", "SELECT i.id, i.invoice_no, w.slug FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE i.status = 'disputed'", ["invoices(status)"], ["invoices(amount)"])]),
    ("pg-ilike-after-equality", [
        ("pg_desk", "SELECT id, subject, state FROM tickets WHERE assignee_id = 3107 AND subject ILIKE '%LOGIN%'", ["tickets(assignee_id)"], ["tickets(subject)"]),
        ("pg_shop", "SELECT id, rating, created_at FROM reviews WHERE customer_id = 8080 AND body ~* 'GOOD item'", ["reviews(customer_id)"], ["reviews(rating)"])]),
    ("pg-null-means-open", [
        ("pg_fleet", "SELECT id, vehicle_id, started_at, remark FROM trips WHERE ended_at IS NULL", ["trips(ended_at)"], ["trips(status)"]),
        ("pg_fleet", "SELECT driver_id, count(*) AS n FROM trips WHERE ended_at IS NULL AND status = 'late' GROUP BY driver_id", ["trips(ended_at, status)", "trips(ended_at)"], ["trips(distance_km)"])]),
    ("pg-window-one-group", [
        ("pg_fleet", "SELECT id, serviced_on, cost, sum(cost) OVER (ORDER BY serviced_on, id) AS running FROM service_logs WHERE vehicle_id = 1234", ["service_logs(vehicle_id)", "service_logs(vehicle_id, serviced_on)"], ["service_logs(cost)"]),
        ("pg_shop", "SELECT id, rating, lag(rating) OVER w AS prev FROM reviews WHERE customer_id = 1977 WINDOW w AS (ORDER BY created_at)", ["reviews(customer_id)", "reviews(customer_id, created_at)"], ["reviews(rating)"])]),
    ("pg-top-by-column", [
        ("pg_shop", "SELECT id, product_id, helpful FROM reviews ORDER BY helpful DESC, id DESC LIMIT 10", ["reviews(helpful, id)", "reviews(helpful)"], ["reviews(rating)"]),
        ("pg_fleet", "SELECT t.id, t.distance_km, d.name FROM trips t JOIN drivers d ON d.id = t.driver_id ORDER BY t.distance_km DESC, t.id LIMIT 20", ["trips(distance_km DESC, id)", "trips(distance_km)"], ["trips(status)"])]),
    ("pg-equality-and-range", [
        ("pg_fleet", "SELECT id, vehicle_id, recorded_at FROM pings WHERE event_type = 'crash' AND recorded_at >= '2026-07-01' AND recorded_at < '2026-10-01'", ["pings(event_type, recorded_at)", "pings(event_type)"], ["pings(speed)"]),
        ("pg_shop", "SELECT id, product_id, helpful FROM reviews WHERE rating = 5 AND helpful BETWEEN 297 AND 299", ["reviews(rating, helpful)", "reviews(helpful)"], ["reviews(customer_id)"])]),
    ("pg-collect-one-group", [
        ("pg_desk", "SELECT ticket_id, string_agg(kind, ' > ' ORDER BY created_at) AS trail FROM ticket_events WHERE ticket_id IN (1204, 88001) GROUP BY ticket_id", ["ticket_events(ticket_id)", "ticket_events(ticket_id, created_at)"], ["ticket_events(kind)"]),
        ("pg_clinic", "SELECT visit_id, array_agg(drug_code ORDER BY id) AS drugs FROM prescriptions WHERE visit_id = 90210 GROUP BY visit_id", ["prescriptions(visit_id)"], ["prescriptions(dose)"])]),
    ("pg-prefix-with-plain-index", [
        ("pg_fleet", "SELECT id, route_code, distance_km FROM trips WHERE route_code LIKE 'NORTH-004%'", ["trips(route_code varchar_pattern_ops)"], ["trips(distance_km)"]),
        ("pg_shop", "SELECT id, sku, price FROM products WHERE sku LIKE 'KIT-0012%'", ["products(sku varchar_pattern_ops)"], ["products(price)"])]),
    ("pg-recursive-children", [
        ("pg_desk", "WITH RECURSIVE tree AS (SELECT id, subject, 0 AS depth FROM tickets WHERE id = 1500 UNION ALL SELECT t.id, t.subject, tree.depth + 1 FROM tickets t JOIN tree ON t.parent_id = tree.id WHERE tree.depth < 4) SELECT id, subject, depth FROM tree", ["tickets(parent_id)"], ["tickets(priority)"]),
        ("pg_shop", "WITH RECURSIVE chain AS (SELECT id, name, 0 AS depth FROM customers WHERE id = 15 UNION ALL SELECT c.id, c.name, chain.depth + 1 FROM customers c JOIN chain ON c.referrer_id = chain.id WHERE chain.depth < 3) SELECT count(*) FROM chain", ["customers(referrer_id)"], ["customers(tier)"])]),
    ("pg-series-join", [
        ("pg_desk", "SELECT d.day, count(e.id) AS n FROM generate_series(timestamptz '2026-03-01', timestamptz '2026-03-05', interval '1 day') AS d(day) LEFT JOIN ticket_events e ON e.created_at >= d.day AND e.created_at < d.day + interval '1 day' GROUP BY d.day ORDER BY d.day", ["ticket_events(created_at)"], ["ticket_events(kind)"]),
        ("pg_shop", "SELECT d.day, sum(o.total) AS amount FROM generate_series(timestamp '2026-04-01', timestamp '2026-04-03', interval '1 day') AS d(day) JOIN orders o ON o.shipped_at >= d.day AND o.shipped_at < d.day + interval '1 day' GROUP BY d.day", ["orders(shipped_at)"], ["orders(total)"])]),
    ("pg-delivered-range", [
        ("pg_shop", "SELECT id, tracking_no, carrier FROM shipments WHERE delivered_at >= '2026-05-05' AND delivered_at < '2026-05-06'", ["shipments(delivered_at)"], ["shipments(carrier)"]),
        ("pg_fleet", "SELECT s.id, v.plate, s.cost FROM service_logs s JOIN vehicles v ON v.id = s.vehicle_id WHERE s.serviced_on = DATE '2026-05-05'", ["service_logs(serviced_on)"], ["service_logs(cost)"])]),
    ("pg-in-subquery-child", [
        ("pg_fleet", "SELECT p.id, p.recorded_at, p.speed FROM pings p WHERE p.vehicle_id IN (SELECT v.id FROM vehicles v WHERE v.depot_id = 7 AND NOT v.active)", ["pings(vehicle_id)"], ["pings(speed)"]),
        ("pg_desk", "SELECT count(*) FROM ticket_events WHERE ticket_id IN (SELECT id FROM tickets WHERE workspace_id = 777)", ["ticket_events(ticket_id)"], ["ticket_events(kind)"])]),
    ("pg-greatest-child", [
        ("pg_shop", "SELECT max(created_at) AS last_at, min(created_at) AS first_at FROM reviews WHERE customer_id = 501", ["reviews(customer_id, created_at)", "reviews(customer_id)"], ["reviews(rating)"]),
        ("pg_clinic", "SELECT v.id, (SELECT max(p.days) FROM prescriptions p WHERE p.visit_id = v.id) AS longest FROM visits v WHERE v.patient_id = 4242", ["prescriptions(visit_id)", "prescriptions(visit_id, days)"], ["prescriptions(days, dose)"])]),
]

REWRITE = [
    ("pg-date-trunc-day", [
        ("pg_shop", "SELECT id, order_no, total FROM orders WHERE date_trunc('day', created_at) = '2026-05-17'", ["SELECT id, order_no, total FROM orders WHERE created_at >= '2026-05-17' AND created_at < '2026-05-18'"], ["SELECT id, order_no, total FROM orders WHERE created_at = '2026-05-17'"]),
        ("pg_fleet", "SELECT id, vehicle_id, speed FROM pings WHERE date_trunc('hour', recorded_at) = timestamptz '2026-07-01 10:00:00'", ["SELECT id, vehicle_id, speed FROM pings WHERE recorded_at >= '2026-07-01 10:00:00' AND recorded_at < '2026-07-01 11:00:00'"], [])]),
    ("pg-date-trunc-month", [
        ("pg_clinic", "SELECT count(*) AS n, sum(fee) AS fee FROM visits WHERE date_trunc('month', visited_at) = '2025-04-01'", ["SELECT count(*) AS n, sum(fee) AS fee FROM visits WHERE visited_at >= '2025-04-01' AND visited_at < '2025-05-01'"], []),
        ("pg_desk", "SELECT id, invoice_no, amount FROM invoices WHERE date_trunc('month', issued_on) = date '2026-03-01' AND status = 'due'", ["SELECT id, invoice_no, amount FROM invoices WHERE issued_on >= '2026-03-01' AND issued_on < '2026-04-01' AND status = 'due'"], [])]),
    ("pg-to-char", [
        ("pg_desk", "SELECT id, subject, state FROM tickets WHERE to_char(opened_at, 'YYYY-MM-DD') = '2026-04-15'", ["SELECT id, subject, state FROM tickets WHERE opened_at >= '2026-04-15' AND opened_at < '2026-04-16'"], []),
        ("pg_shop", "SELECT count(*) AS n, sum(total) AS amount FROM orders WHERE to_char(created_at, 'YYYYMM') = '202603'", ["SELECT count(*) AS n, sum(total) AS amount FROM orders WHERE created_at >= '2026-03-01' AND created_at < '2026-04-01'"], [])]),
    ("pg-cast-to-date", [
        ("pg_shop", "SELECT id, order_no, status FROM orders WHERE created_at::date = '2026-07-14'", ["SELECT id, order_no, status FROM orders WHERE created_at >= '2026-07-14' AND created_at < '2026-07-15'"], []),
        ("pg_clinic", "SELECT id, chart_no, value FROM lab_results WHERE taken_at::date BETWEEN '2026-02-14' AND '2026-02-16'", ["SELECT id, chart_no, value FROM lab_results WHERE taken_at >= '2026-02-14' AND taken_at < '2026-02-17'"], [])]),
    ("pg-extract-year", [
        ("pg_clinic", "SELECT id, name, region FROM patients WHERE extract(year FROM birth_on) = 1961", ["SELECT id, name, region FROM patients WHERE birth_on >= '1961-01-01' AND birth_on < '1962-01-01'"], []),
        ("pg_fleet", "SELECT id, name, team_id FROM drivers WHERE date_part('year', hired_on) = 2021 AND team_id = 12", ["SELECT id, name, team_id FROM drivers WHERE hired_on >= '2021-01-01' AND hired_on < '2022-01-01' AND team_id = 12"], [])]),
    ("pg-interval-on-column", [
        ("pg_shop", "SELECT id, order_no, status FROM orders WHERE created_at + interval '7 days' > '2026-12-19'", ["SELECT id, order_no, status FROM orders WHERE created_at > timestamp '2026-12-19' - interval '7 days'"], []),
        ("pg_desk", "SELECT id, workspace_id, amount FROM invoices WHERE issued_on + 30 > date '2026-12-28'", ["SELECT id, workspace_id, amount FROM invoices WHERE issued_on > date '2026-12-28' - 30"], [])]),
    ("pg-elapsed-interval", [
        ("pg_shop", "SELECT id, order_no, total FROM orders WHERE timestamp '2026-12-13 08:00:00' - created_at < interval '2 hours'", ["SELECT id, order_no, total FROM orders WHERE created_at > timestamp '2026-12-13 08:00:00' - interval '2 hours'"], []),
        ("pg_clinic", "SELECT id, chart_no, test_code FROM lab_results WHERE taken_at - timestamp '2026-11-20 00:00:00' >= interval '6 days'", ["SELECT id, chart_no, test_code FROM lab_results WHERE taken_at >= timestamp '2026-11-20 00:00:00' + interval '6 days'"], [])]),
    ("pg-elapsed-epoch", [
        ("pg_desk", "SELECT id, subject, state FROM tickets WHERE extract(epoch FROM (timestamp '2026-12-13 08:00:00' - opened_at)) < 7200", ["SELECT id, subject, state FROM tickets WHERE opened_at > timestamp '2026-12-13 08:00:00' - interval '7200 seconds'"], []),
        ("pg_shop", "SELECT id, order_no, status FROM orders WHERE extract(epoch FROM (timestamp '2026-12-12 00:00:00' - created_at)) / 3600 <= 12", ["SELECT id, order_no, status FROM orders WHERE created_at >= timestamp '2026-12-12 00:00:00' - interval '12 hours'"], [])]),
    ("pg-id-as-text", [
        ("pg_shop", "SELECT id, order_no, total FROM orders WHERE id::text = '43210'", ["SELECT id, order_no, total FROM orders WHERE id = 43210"], []),
        ("pg_desk", "SELECT t.id, t.subject, t.state FROM tickets t WHERE CAST(t.workspace_id AS varchar) = '340'", ["SELECT t.id, t.subject, t.state FROM tickets t WHERE t.workspace_id = 340"], [])]),
    ("pg-coalesce-time", [
        ("pg_fleet", "SELECT id, vehicle_id, kind FROM service_logs WHERE COALESCE(next_due_on, '1970-01-01') >= '2027-04-20'", ["SELECT id, vehicle_id, kind FROM service_logs WHERE next_due_on >= '2027-04-20'"], ["SELECT id, vehicle_id, kind FROM service_logs WHERE next_due_on >= '2027-04-20' OR next_due_on IS NULL"]),
        ("pg_shop", "SELECT id, tracking_no FROM shipments WHERE COALESCE(promised_on, date '1900-01-01') = '2026-05-05'", ["SELECT id, tracking_no FROM shipments WHERE promised_on = '2026-05-05'"], [])]),
    ("pg-not-distinct-from", [
        ("pg_shop", "SELECT id, order_no, total FROM orders WHERE customer_id IS NOT DISTINCT FROM 4321", ["SELECT id, order_no, total FROM orders WHERE customer_id = 4321"], []),
        ("pg_clinic", "SELECT id, visited_at, fee FROM visits WHERE patient_id IS NOT DISTINCT FROM 5150", ["SELECT id, visited_at, fee FROM visits WHERE patient_id = 5150"], [])]),
    ("pg-math-on-key", [
        ("pg_shop", "SELECT id, order_no, status FROM orders WHERE customer_id + 0 = 27182", ["SELECT id, order_no, status FROM orders WHERE customer_id = 27182"], []),
        ("pg_desk", "SELECT id, ticket_id, kind FROM ticket_events WHERE id / 1000 = 45", ["SELECT id, ticket_id, kind FROM ticket_events WHERE id >= 45000 AND id < 46000"], [])]),
    ("pg-or-across-tables", [
        ("pg_desk", "SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE w.slug = 'team-00042' OR i.invoice_no = 'INV00001234'", ["SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE w.slug = 'team-00042' UNION SELECT i.id, i.invoice_no FROM invoices i JOIN workspaces w ON w.id = i.workspace_id WHERE i.invoice_no = 'INV00001234'"], []),
        ("pg_shop", "SELECT o.id, o.total FROM orders o JOIN customers c ON c.id = o.customer_id WHERE c.email = 'user4242@mail.test' OR o.order_no = '512345'", ["SELECT o.id, o.total FROM orders o JOIN customers c ON c.id = o.customer_id WHERE c.email = 'user4242@mail.test' UNION SELECT o.id, o.total FROM orders o JOIN customers c ON c.id = o.customer_id WHERE o.order_no = '512345'"], [])]),
    ("pg-materialized-cte", [
        ("pg_shop", "WITH recent AS MATERIALIZED (SELECT id, order_no, customer_id, total FROM orders) SELECT id, order_no, total FROM recent WHERE customer_id = 4321", ["SELECT id, order_no, total FROM orders WHERE customer_id = 4321"], []),
        ("pg_clinic", "WITH v AS MATERIALIZED (SELECT id, patient_id, fee, visited_at FROM visits) SELECT p.name, v.fee, v.visited_at FROM patients p JOIN v ON v.patient_id = p.id WHERE p.chart_no = 'P0005150'", ["SELECT p.name, v.fee, v.visited_at FROM patients p JOIN visits v ON v.patient_id = p.id WHERE p.chart_no = 'P0005150'"], [])]),
    ("pg-deep-offset", [
        ("pg_desk", "SELECT id, title, body FROM articles ORDER BY published_at, id LIMIT 20 OFFSET 50000", ["SELECT a.id, a.title, a.body FROM articles a JOIN (SELECT id FROM articles ORDER BY published_at, id LIMIT 20 OFFSET 50000) p ON p.id = a.id ORDER BY a.published_at, a.id"], []),
        ("pg_shop", "SELECT id, order_no, memo, status FROM orders ORDER BY created_at DESC, id DESC LIMIT 10 OFFSET 150000", ["SELECT o.id, o.order_no, o.memo, o.status FROM orders o JOIN (SELECT id FROM orders ORDER BY created_at DESC, id DESC LIMIT 10 OFFSET 150000) p ON p.id = o.id ORDER BY o.created_at DESC, o.id DESC"], [])]),
    ("pg-joined-text-key", [
        ("pg_shop", "SELECT id, total, status FROM orders WHERE 'ORD-' || order_no = 'ORD-512345'", ["SELECT id, total, status FROM orders WHERE order_no = '512345'"], []),
        ("pg_desk", "SELECT id, plan, created_at FROM workspaces w WHERE EXISTS (SELECT 1 FROM invoices i WHERE i.workspace_id = w.id AND 'NO:' || i.invoice_no = 'NO:INV00001234')", ["SELECT id, plan, created_at FROM workspaces w WHERE EXISTS (SELECT 1 FROM invoices i WHERE i.workspace_id = w.id AND i.invoice_no = 'INV00001234')"], [])]),
]

NONE = [
    ("pg-lower-email", [
        ("pg_desk", "SELECT id, workspace_id, role FROM members WHERE lower(email) = 'member321@corp.test'", [], []),
        ("pg_fleet", "SELECT id, plate, remark FROM trips JOIN (SELECT id AS vid, plate FROM vehicles) v ON v.vid = trips.vehicle_id WHERE upper(remark) = 'ROAD NOTE X'", [], [])]),
    ("pg-ilike-anywhere", [
        ("pg_fleet", "SELECT id, vehicle_id, note FROM service_logs WHERE note ILIKE '%GEARBOX%'", [], []),
        ("pg_shop", "SELECT id, order_no, memo FROM orders WHERE memo ~ 'gift.*wrap'", [], [])]),
    ("pg-jsonb-contains", [
        ("pg_desk", "SELECT id, ticket_id, payload FROM ticket_events WHERE payload @> '{\"source\": \"api\", \"size\": 4999}'", [], []),
        ("pg_clinic", "SELECT id, chart_no, raw FROM lab_results WHERE raw->>'device' = 'dev17'", [], [])]),
    ("pg-random-rows", [
        ("pg_shop", "SELECT id, name, price FROM products ORDER BY random() LIMIT 5", [], []),
        ("pg_desk", "SELECT id, subject, state FROM tickets WHERE random() < 0.0002", [], [])]),
    ("pg-export-all", [
        ("pg_shop", "SELECT id, order_no, customer_id, total, memo, created_at FROM orders WHERE status <> 'hold'", [], []),
        ("pg_desk", "SELECT w.slug, a.id, a.title, a.body FROM articles a JOIN workspaces w ON w.id = a.workspace_id", [], [])]),
    ("pg-hour-of-day", [
        ("pg_fleet", "SELECT id, vehicle_id, speed, meta FROM pings WHERE extract(hour FROM recorded_at) = 3", [], []),
        ("pg_clinic", "SELECT id, name, phone FROM patients WHERE to_char(birth_on, 'MM-DD') = '05-05'", [], [])]),
    ("pg-text-length", [
        ("pg_shop", "SELECT id, order_no, memo, total FROM orders WHERE length(memo) = 10 AND length(order_no) > 6", [], []),
        ("pg_desk", "SELECT avg(length(body)) AS avg_len, max(length(body)) AS max_len FROM articles", [], [])]),
    ("pg-modulo-sample", [
        ("pg_fleet", "SELECT id, vehicle_id, remark FROM trips WHERE id % 10 = 4", [], []),
        ("pg_shop", "SELECT id, order_no, memo FROM orders WHERE mod(id, 7) = 3", [], [])]),
]

TYPES = [(k, g, c) for g, group in (("index", INDEX), ("rewrite", REWRITE), ("none", NONE)) for k, c in group]
