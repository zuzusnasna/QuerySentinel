"""대량 데이터(orders 200만 행, trips·customers 등)에서 규칙의 효과를 잰다.

준비: docker start qs-eval-mysql qs-eval-pg
      python big.py                                  (live_big과 live_pg_big을 새로 만들고 cases_big.json을 쓴다)
      python run_rules.py rules-big cases_big.json
"""
import json
from pathlib import Path

import db
import pg
from domains import DOMAINS, h

# live_seq.seq는 1~100만이라, 200만 행은 두 번 겹쳐 만든다
TWICE = "(SELECT n FROM live_seq.seq UNION ALL SELECT n + 1000000 FROM live_seq.seq) s"
DAY = "TIMESTAMP('2025-01-01') + INTERVAL {} SECOND"

BIG = [
    "CREATE TABLE customers (id BIGINT PRIMARY KEY, name VARCHAR(40), email VARCHAR(60), country CHAR(2), UNIQUE KEY uq_customers_email (email))",
    "CREATE TABLE orders (id BIGINT PRIMARY KEY, customer_id BIGINT, order_no VARCHAR(20), status VARCHAR(12), total DECIMAL(10,2), created_at DATETIME, "
    "coupon_code VARCHAR(8), UNIQUE KEY uq_orders_no (order_no), KEY idx_orders_customer (customer_id), KEY idx_orders_created (created_at))",
    "CREATE TABLE vehicles (id BIGINT PRIMARY KEY, depot_id INT, model VARCHAR(20))",
    "CREATE TABLE trips (id BIGINT PRIMARY KEY, vehicle_id BIGINT, started_at DATETIME, distance_km INT, KEY idx_trips_vehicle (vehicle_id))",
    f"INSERT INTO customers SELECT n, CONCAT('name', n), CONCAT('user', n, '@mail.test'), IF({h('country', 5)} = 0, 'KR', 'US') FROM live_seq.seq WHERE n <= 200000",
    f"INSERT INTO orders SELECT n, 1 + {h('customer', 200000)}, CONCAT('O', LPAD(n, 10, '0')), "
    f"ELT(1 + {h('status', 20)} DIV 6, 'paid', 'shipped', 'cancelled', 'hold'), {h('total', 100000)} / 100, {DAY.format(h('at', 63000000))}, "
    f"IF({h('has', 10)} = 0, CONCAT('C', {h('coupon', 1000)}), NULL) FROM {TWICE}",
    f"INSERT INTO vehicles SELECT n, {h('depot', 100)}, CONCAT('m', n % 30) FROM live_seq.seq WHERE n <= 20000",
    f"INSERT INTO trips SELECT n, 1 + {h('vehicle', 19000)}, {DAY.format(h('start', 63000000))}, {h('km', 1000)} FROM live_seq.seq",
]

BOTH = {
    "distinct-join": "SELECT DISTINCT c.id, c.email FROM customers c JOIN orders o ON o.customer_id = c.id WHERE c.country = 'KR' AND o.total > 500",
    "latest-row": "SELECT x.id, x.vehicle_id FROM (SELECT id, vehicle_id, ROW_NUMBER() OVER (PARTITION BY vehicle_id ORDER BY id DESC) AS rn FROM trips) x WHERE x.rn = 1",
    "aggregate-after-join": "SELECT c.id, c.name, s.amount FROM customers c JOIN (SELECT customer_id, SUM(total) AS amount FROM orders GROUP BY customer_id) s "
                            "ON s.customer_id = c.id WHERE c.id < 100",
    "or-across-join": "SELECT o.id, c.email FROM orders o JOIN customers c ON c.id = o.customer_id WHERE o.order_no = 'O0000500010' OR c.email = 'user5@mail.test'",
    "count-exists": "SELECT v.id FROM vehicles v WHERE (SELECT COUNT(t.id) FROM trips t WHERE t.vehicle_id = v.id) >= 1 AND v.depot_id = 7",
    "not-or": "SELECT id, total FROM orders WHERE NOT (created_at < '2026-12-01' OR created_at >= '2026-12-02')",
    "global-top": "SELECT z.id, z.total FROM (SELECT id, total, created_at, ROW_NUMBER() OVER (ORDER BY created_at DESC, id DESC) AS pos FROM orders) z WHERE z.pos <= 25",
    "scalar-max": "SELECT v.id, (SELECT MAX(t.started_at) FROM trips t WHERE t.vehicle_id = v.id) AS last_trip FROM vehicles v WHERE v.depot_id = 3",
    "date-function": "SELECT COUNT(*) FROM orders WHERE DATE(created_at) = '2026-03-15'",
    "covering-aggregate": "SELECT status, COUNT(*) AS n, SUM(total) AS amount FROM orders WHERE created_at >= '2026-03-01' AND created_at < '2026-03-20' GROUP BY status",
    "arithmetic": "SELECT id FROM orders WHERE total * 2 > 1998",
    "wasted-range": "SELECT id, total FROM orders WHERE status = 'hold' AND customer_id IN (5, 6, 7, 8) AND created_at >= '2026-06-01'",
}


def main():
    DOMAINS["big"] = BIG
    db.load(["big"])
    pg.load(["big"])
    cases = [{"id": prefix + name, "kind": name, "group": "rewrite", "domain": domain, "query": query}
             for prefix, domain in (("", "big"), ("pg-", "pg_big")) for name, query in BOTH.items()]
    Path(__file__).with_name("cases_big.json").write_text(json.dumps(cases, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
