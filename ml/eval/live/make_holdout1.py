"""보류 세트 h1. 2026-12-26에 규칙을 더 고치기 전에 적었다. 실패 사례는 보지 않고 건수만 센다.
보고 규칙을 맞추면 그때부터 보류 세트가 아니다. 고칠 수 없는 문제가 섞여 있어도 나중에 빼지 않는다."""
import json
from pathlib import Path

CASES = [
    # 도메인, id, 쿼리, PostgreSQL 문장(없으면 MySQL 전용, ""이면 같은 문장)
    ("shop", "month-format", "SELECT id, total FROM orders WHERE DATE_FORMAT(created_at, '%Y%m') = '202602' AND status = 'hold'",
     "SELECT id, total FROM orders WHERE to_char(created_at, 'YYYYMM') = '202602' AND status = 'hold'"),
    ("shop", "unix-compare", "SELECT id, order_no FROM orders WHERE UNIX_TIMESTAMP(created_at) >= UNIX_TIMESTAMP('2026-12-01')",
     "SELECT id, order_no FROM orders WHERE EXTRACT(EPOCH FROM created_at) >= EXTRACT(EPOCH FROM TIMESTAMP '2026-12-01')"),
    ("shop", "age-arithmetic", "SELECT id, email FROM customers WHERE signup_at + INTERVAL 30 DAY < '2025-02-15'",
     "SELECT id, email FROM customers WHERE signup_at + INTERVAL '30 days' < '2025-02-15'"),
    ("shop", "left-prefix", "SELECT id, sku, price FROM products WHERE LEFT(sku, 8) = 'MUG-0012'", ""),
    ("shop", "substr-prefix", "SELECT id, email FROM customers WHERE SUBSTRING(email, 1, 8) = 'user1234'", ""),
    ("shop", "instr-prefix", "SELECT id, sku FROM products WHERE INSTR(sku, 'TOY-0009') = 1", "SELECT id, sku FROM products WHERE strpos(sku, 'TOY-0009') = 1"),
    ("shop", "ifnull-coupon", "SELECT id, total FROM orders WHERE IFNULL(coupon_code, '') = 'C17'", "SELECT id, total FROM orders WHERE COALESCE(coupon_code, '') = 'C17'"),
    ("shop", "string-number", "SELECT id, total FROM orders WHERE order_no = 612345", None),
    ("shop", "or-same-column", "SELECT id, total FROM orders WHERE customer_id = 11 OR customer_id = 12 OR customer_id = 13", ""),
    ("shop", "or-two-indexes", "SELECT id, total FROM orders WHERE customer_id = 4242 OR order_no = '600000'", ""),
    ("shop", "not-exists-anti", "SELECT c.id, c.email FROM customers c WHERE c.tier = 'vip' AND NOT EXISTS (SELECT 1 FROM reviews r WHERE r.customer_id = c.id)", ""),
    ("shop", "left-join-null", "SELECT o.id, o.order_no FROM orders o LEFT JOIN shipments s ON s.order_ref = o.id WHERE o.status = 'hold' AND s.id IS NULL", ""),
    ("shop", "in-subquery", "SELECT id, total FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE country = 'IS')", ""),
    ("shop", "exists-unindexed", "SELECT p.id, p.sku FROM products p WHERE p.category_id = 7 AND EXISTS (SELECT 1 FROM order_items i WHERE i.product_id = p.id AND i.qty = 5)", ""),
    ("shop", "count-subquery-zero", "SELECT c.id FROM customers c WHERE c.tier = 'vip' AND (SELECT COUNT(*) FROM reviews r WHERE r.customer_id = c.id) = 0", ""),
    ("shop", "scalar-sum", "SELECT c.id, c.name, (SELECT SUM(o.total) FROM orders o WHERE o.customer_id = c.id) AS spent FROM customers c WHERE c.tier = 'vip'", ""),
    ("shop", "max-row-self", "SELECT o.id, o.customer_id, o.total FROM orders o WHERE o.customer_id = 77 AND o.created_at = (SELECT MAX(x.created_at) FROM orders x WHERE x.customer_id = o.customer_id)", ""),
    ("shop", "top-by-total", "SELECT id, order_no, total FROM orders ORDER BY total DESC, id DESC LIMIT 20", ""),
    ("shop", "status-sorted", "SELECT id, order_no, created_at FROM orders WHERE status = 'hold' ORDER BY created_at DESC LIMIT 20", ""),
    ("shop", "count-filtered", "SELECT COUNT(*) FROM orders WHERE status = 'cancelled' AND total > 800", ""),
    ("shop", "group-recent", "SELECT customer_id, COUNT(*) AS n FROM orders WHERE created_at >= '2026-12-01' GROUP BY customer_id HAVING COUNT(*) > 2", ""),
    ("shop", "sum-by-product", "SELECT product_id, SUM(qty) AS sold FROM order_items WHERE product_id BETWEEN 100 AND 140 GROUP BY product_id", ""),
    ("shop", "review-join-sort", "SELECT r.id, r.rating, c.email FROM reviews r JOIN customers c ON c.id = r.customer_id WHERE r.rating = 1 AND r.helpful > 290", ""),
    ("shop", "distinct-filter", "SELECT DISTINCT p.id, p.sku FROM products p JOIN order_items i ON i.product_id = p.id WHERE p.category_id = 3 AND i.qty = 5", ""),
    ("shop", "union-dedupe", "SELECT customer_id FROM orders WHERE status = 'hold' UNION SELECT customer_id FROM reviews WHERE rating = 1 AND helpful > 295", ""),
    ("shop", "price-arithmetic", "SELECT id, sku FROM products WHERE price + 10 < 12", ""),
    ("shop", "abs-range", "SELECT id, total FROM orders WHERE ABS(total - 500) < 1", ""),
    ("shop", "floor-equal", "SELECT id, total FROM orders WHERE FLOOR(total) = 250", ""),
    ("shop", "time-diff-ship", "SELECT id, order_no FROM orders WHERE TIMESTAMPDIFF(DAY, created_at, '2026-12-31') < 3", None),
    ("fleet", "date-between", "SELECT id, vehicle_id FROM trips WHERE DATE(started_at) BETWEEN '2026-03-01' AND '2026-03-02'", ""),
    ("fleet", "weekly-ping", "SELECT vehicle_id, MAX(speed) AS top FROM pings WHERE recorded_at > '2026-07-01' AND recorded_at < '2026-07-02' GROUP BY vehicle_id", ""),
    ("fleet", "vehicle-latest-ping", "SELECT * FROM pings WHERE vehicle_id = 42 ORDER BY recorded_at DESC LIMIT 1", ""),
    ("fleet", "fw-json", "SELECT id, vehicle_id FROM pings WHERE firmware = 'v7' AND speed > 100", ""),
    ("fleet", "open-trips", "SELECT id, vehicle_id, started_at FROM trips WHERE ended_at IS NULL ORDER BY started_at DESC LIMIT 20", ""),
    ("fleet", "cost-by-kind", "SELECT kind, SUM(cost) AS cost FROM service_logs WHERE serviced_on >= '2026-06-01' AND serviced_on < '2026-06-08' GROUP BY kind", ""),
    ("fleet", "plate-join", "SELECT t.id, t.distance_km FROM trips t JOIN vehicles v ON v.id = t.vehicle_id WHERE v.plate = 'ICN-00040' ORDER BY t.started_at DESC LIMIT 10", ""),
    ("fleet", "driver-month", "SELECT COUNT(*) FROM trips WHERE driver_id = 77 AND YEAR(started_at) = 2026", "SELECT COUNT(*) FROM trips WHERE driver_id = 77 AND EXTRACT(YEAR FROM started_at) = 2026"),
    ("fleet", "due-soon", "SELECT id, vehicle_id, next_due_on FROM service_logs WHERE DATEDIFF(next_due_on, '2026-06-01') BETWEEN 0 AND 3", None),
    ("fleet", "route-suffix-count", "SELECT route_code, COUNT(*) FROM trips WHERE status = 'aborted' AND distance_km > 500 GROUP BY route_code", ""),
    ("desk", "open-unassigned", "SELECT id, subject FROM tickets WHERE assignee_id IS NULL AND state = 'open' ORDER BY opened_at DESC LIMIT 25", ""),
    ("desk", "member-email-ci", "SELECT id, role FROM members WHERE LOWER(TRIM(email)) = 'member900@corp.test'", ""),
    ("desk", "events-of-ticket", "SELECT id, kind, created_at FROM ticket_events WHERE ticket_id = 9001 ORDER BY created_at", ""),
    ("desk", "ticket-event-counts", "SELECT t.id, COUNT(e.id) AS n FROM tickets t LEFT JOIN ticket_events e ON e.ticket_id = t.id WHERE t.workspace_id = 5 AND t.state = 'open' GROUP BY t.id", ""),
    ("desk", "unpaid-old", "SELECT id, invoice_no, amount FROM invoices WHERE paid_at IS NULL AND issued_on < '2026-01-10'", ""),
    ("desk", "article-lang", "SELECT id, title FROM articles WHERE lang = 'ko' AND views > 99000 ORDER BY views DESC LIMIT 10", ""),
    ("desk", "closed-duration", "SELECT id FROM tickets WHERE closed_at IS NOT NULL AND closed_at < '2026-01-03'", ""),
    ("desk", "workspace-latest", "SELECT w.id, w.slug, (SELECT MAX(i.issued_on) FROM invoices i WHERE i.workspace_id = w.id) AS last_issued FROM workspaces w WHERE w.plan = 'enterprise'", ""),
    ("clinic", "patient-visits", "SELECT v.id, v.visited_at, v.fee FROM visits v JOIN patients p ON p.id = v.patient_id WHERE p.chart_no = 'C000123' ORDER BY v.visited_at DESC", None),
    ("clinic", "dept-day", "SELECT dept, COUNT(*) FROM visits WHERE DATE(visited_at) = '2025-05-05' GROUP BY dept", ""),
    ("clinic", "drug-recent", "SELECT id, visit_id FROM prescriptions WHERE drug_code = 'D0042' AND issued_at >= '2026-06-01'", ""),
    ("clinic", "lab-latest", "SELECT test_code, value FROM lab_results WHERE chart_no = 'C000777' ORDER BY taken_at DESC LIMIT 5", ""),
    ("clinic", "birthday-year", "SELECT id, name FROM patients WHERE YEAR(birth_on) = 1980 AND region = 'seoul'", "SELECT id, name FROM patients WHERE date_part('year', birth_on) = 1980 AND region = 'seoul'"),
    ("clinic", "doctor-load", "SELECT d.name, COUNT(v.id) AS n FROM doctors d JOIN visits v ON v.doctor_id = d.id WHERE v.visited_at >= '2025-06-01' AND v.visited_at < '2025-06-03' GROUP BY d.id, d.name", ""),
]

rows = [{"id": "h1-" + name, "kind": name, "group": "holdout", "domain": domain, "query": sql} for domain, name, sql, _ in CASES]
rows += [{"id": "pg-h1-" + name, "kind": name, "group": "holdout", "domain": "pg_" + domain, "query": pg or sql} for domain, name, sql, pg in CASES if pg is not None]
(Path(__file__).parent / "cases_holdout1.json").write_text(json.dumps(rows, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
print(len(rows))
