"""규칙 전용 봉인 세트. 규칙을 만들기 전에 적었고, 결과를 보고 규칙을 고치면 더는 봉인용이 아니다.
정답안 없이 run_rules.py로 잰다. 검증을 통과한 수정안이 있으면 푼 것, 결과가 다른 수정안이 나오면 오답이다."""
import json
from pathlib import Path

CASES = [
    # 도메인, id, 쿼리
    ("shop", "distinct-join-1", "SELECT DISTINCT c.id, c.email FROM customers c JOIN orders o ON o.customer_id = c.id WHERE o.created_at >= '2026-06-01' AND o.created_at < '2026-06-02' AND c.country = 'KR' ORDER BY c.id"),
    ("desk", "distinct-join-2", "SELECT DISTINCT w.id, w.slug, w.plan FROM workspaces w INNER JOIN tickets t ON t.workspace_id = w.id WHERE w.plan = 'enterprise'"),
    ("fleet", "distinct-join-trap", "SELECT DISTINCT v.depot_id, v.model FROM vehicles v JOIN trips t ON t.vehicle_id = v.id WHERE v.depot_id = 7"),
    ("shop", "not-wrapped-1", "SELECT id, order_no FROM orders WHERE NOT (DATE(created_at) > '2026-01-02')"),
    ("fleet", "not-wrapped-2", "SELECT id, plate FROM vehicles WHERE NOT (id + 5 < 5000)"),
    ("desk", "not-wrapped-3", "SELECT id, subject FROM tickets WHERE NOT (opened_at < '2026-12-01' OR opened_at >= '2026-12-02')"),
    ("desk", "or-join-1", "SELECT t.id, t.subject FROM tickets t JOIN workspaces w ON w.id = t.workspace_id WHERE t.opened_at < '2026-01-01 01:00:00' OR w.slug = 'team-00077'"),
    ("shop", "or-join-trap", "SELECT c.country, o.status FROM customers c JOIN orders o ON o.customer_id = c.id WHERE c.email = 'user5@mail.test' OR o.order_no = '500010'"),
    ("desk", "latest-row-1", "SELECT x.id, x.workspace_id, x.amount FROM (SELECT i.id, i.workspace_id, i.amount, ROW_NUMBER() OVER (PARTITION BY i.workspace_id ORDER BY i.id DESC) AS r FROM invoices i) x WHERE x.r = 1"),
    ("shop", "latest-row-trap", "SELECT x.id, x.customer_id FROM (SELECT o.id, o.customer_id, ROW_NUMBER() OVER (PARTITION BY o.customer_id ORDER BY o.total DESC) AS r FROM orders o) x WHERE x.r = 1"),
    ("desk", "cte-agg-1", "WITH billed AS (SELECT workspace_id, SUM(amount) AS total FROM invoices GROUP BY workspace_id) SELECT w.slug, b.total FROM workspaces w JOIN billed b ON b.workspace_id = w.id WHERE w.id = 31"),
    ("fleet", "cte-agg-2", "SELECT v.plate, s.km FROM vehicles v JOIN (SELECT vehicle_id, SUM(distance_km) AS km FROM trips GROUP BY vehicle_id) s ON s.vehicle_id = v.id WHERE v.plate IN ('SEL-00010', 'PUS-00010', 'ICN-00010', 'DGU-00010')"),
    ("shop", "in-range-1", "SELECT id, order_no, total FROM orders WHERE status IN ('hold', 'shipped') AND customer_id IN (5, 6, 7, 8) AND created_at >= '2026-08-01'"),
    ("fleet", "in-range-2", "SELECT id, speed FROM pings WHERE vehicle_id IN (10, 20) AND event_type IN ('stop', 'idle') AND recorded_at >= '2026-06-20' AND recorded_at < '2026-06-25'"),
    ("desk", "recursive-1", "WITH RECURSIVE r AS (SELECT id, subject FROM tickets WHERE id = 500 UNION ALL SELECT t.id, t.subject FROM tickets t JOIN r ON t.parent_id = r.id) SELECT id, subject FROM r"),
    ("desk", "exists-join-1", "SELECT w.id, w.slug FROM workspaces w WHERE w.plan = 'enterprise' AND EXISTS (SELECT 1 FROM ticket_events e JOIN tickets t ON t.id = e.ticket_id WHERE t.workspace_id = w.id AND e.kind = 'escalate')"),
    ("shop", "case-default", "SELECT id FROM orders WHERE CASE WHEN shipped_at IS NULL THEN '1970-01-01' ELSE shipped_at END > '2026-12-30'"),
    ("desk", "cast-like", "SELECT id, subject FROM tickets WHERE CAST(opened_at AS CHAR) LIKE '2026-05-05%'"),
    ("shop", "adddate", "SELECT id FROM orders WHERE ADDDATE(created_at, 3) < '2026-01-05'"),
    ("shop", "round", "SELECT id, total FROM orders WHERE ROUND(total) = 100 AND created_at < '2026-03-01'"),
    ("shop", "round-index", "SELECT id, price FROM products WHERE ROUND(price) = 77"),
    ("fleet", "monotonic-order", "SELECT id, started_at FROM trips ORDER BY DATE(started_at), started_at LIMIT 20"),
    ("shop", "func-both", "SELECT id, email FROM customers WHERE DATE(signup_at) = '2025-03-03' AND id + 0 < 30000"),
    ("desk", "year-month", "SELECT COUNT(*) FROM tickets WHERE YEAR(opened_at) = 2026 AND MONTH(opened_at) = 2"),
    ("shop", "count-exists", "SELECT c.id FROM customers c WHERE c.tier = 'vip' AND (SELECT COUNT(*) FROM orders o WHERE o.customer_id = c.id) >= 1"),
    ("fleet", "scalar-latest", "SELECT v.id, (SELECT MAX(t.started_at) FROM trips t WHERE t.vehicle_id = v.id) AS last_trip FROM vehicles v WHERE v.depot_id = 3"),
    ("shop", "deep-page", "SELECT id, order_no FROM orders ORDER BY created_at, id LIMIT 20 OFFSET 150000"),
    ("shop", "join-missing-index", "SELECT r.id, r.rating FROM reviews r JOIN customers c ON c.id = r.customer_id WHERE c.email = 'user42@mail.test'"),
    ("desk", "having-key", "SELECT workspace_id, COUNT(*) FROM tickets GROUP BY workspace_id HAVING workspace_id = 12"),
    ("shop", "no-fix-trim", "SELECT id FROM orders WHERE TRIM(coupon_code) = 'C5'"),
]

PG = [("pg_" + domain, "pg-" + case, sql.replace("CAST(opened_at AS CHAR)", "CAST(opened_at AS text)").replace("ADDDATE(created_at, 3)", "(created_at + INTERVAL '3 days')"))
      for domain, case, sql in CASES if case in (
          "distinct-join-1", "distinct-join-2", "distinct-join-trap", "not-wrapped-1", "not-wrapped-3", "or-join-1", "or-join-trap", "latest-row-1", "latest-row-trap",
          "cte-agg-1", "cte-agg-2", "in-range-1", "recursive-1", "exists-join-1", "case-default", "adddate", "year-month", "count-exists", "scalar-latest")]

rows = [{"id": case, "kind": case.rstrip("-123"), "group": "rewrite", "domain": domain, "query": sql} for domain, case, sql in CASES + PG]
(Path(__file__).parent / "cases_rules_sealed.json").write_text(json.dumps(rows, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
print(len(rows))
