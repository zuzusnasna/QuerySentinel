"""벤치(pAIr)에 없는 스키마로, 효과 없는 인덱스를 빼는 규칙(StaticReview)이 맞는지 임시 DB에서 잰다.

규칙의 단위 테스트(StaticReviewTests의 shop)와 같은 모양이다. measure.py와 같은 컨테이너를 쓰고, h_ 테이블을 만들고 지운다."""
from measure import measure, psql, verdict

SETUP = """drop table if exists h_few, h_many;
-- few: 고객당 주문 3건, many: 고객당 3만 건
create table h_few (id bigint primary key, customer_id bigint, coupon text, state text, paid_at timestamptz, deleted_at timestamptz);
insert into h_few select g, 1 + g % 1000000, 'c' || g % 1000, case when g % 100 = 0 then 'WAIT' else 'DONE' end,
  now() - g * interval '10 seconds', case when g % 20 = 0 then now() end from generate_series(1, 3000000) g;
create table h_many (like h_few including all);
insert into h_many select id, 1 + id % 100, coupon, state, paid_at, deleted_at from h_few;
create index h_few_customer on h_few (customer_id); create index h_many_customer on h_many (customer_id); create index h_few_state on h_few (state);
analyze h_few; analyze h_many;"""

# (이름, 도구가 인덱스를 권하는가, 쿼리, DDL)
CASES = [
    ("고객당 몇 건: ID 인덱스에 컬럼 덧붙이기", False, "select id from h_few where customer_id = 7 and coupon = 'c6'",
     "create index h1 on h_few (customer_id, coupon)"),
    ("고객당 3만 건, 행 수를 앎: 덧붙이기", True, "select id from h_many where customer_id = 7 and coupon = 'c6'",
     "create index h2 on h_many (customer_id, coupon)"),
    ("고객당 3만 건, 행 수를 모름: 덧붙이기(놓치는 경우)", False, "select id from h_many where customer_id = 7 and coupon = 'c6'",
     "create index h3 on h_many (customer_id, coupon)"),
    ("값 종류가 적은 인덱스에 덧붙이기", True, "select id from h_few where state = 'DONE' and paid_at > now() - interval '1 hour'",
     "create index h4 on h_few (state, paid_at)"),
    ("지우지 않음 조건만", False, "select coupon from h_few where deleted_at is null order by id",
     "create index h5 on h_few (deleted_at, id)"),
]

psql(SETUP)
for name, recommended, query, ddl in CASES:
    before, after = measure(query, ddl)
    print(f'{name} | 권장 {"함" if recommended else "안 함"} | {before["ms"]:.2f} → {after["ms"]:.2f}ms | {verdict(before, after)}', flush=True)
psql("drop table h_few, h_many;")
