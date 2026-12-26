-- LIMIT이 없는 ORDER BY에 정렬 컬럼까지 가진 인덱스가 도움이 되는지. 키마다 100행, 1만 행, 10만 행.
\set ON_ERROR_STOP on
set jit = off;
create temp table t as select g id, case when g <= 100000 then 1 when g <= 110000 then 2 else 3 + g / 100 end k,
  (random() * 1e9)::int c, repeat('x', 100) body from generate_series(1, 1000000) g order by random();
create index t_k on t (k);
vacuum analyze t;
\echo '--- (k)'
explain (analyze, buffers, costs off) select * from t where k = 1 order by c;
explain (analyze, buffers, costs off) select * from t where k = 2 order by c;
explain (analyze, buffers, costs off) select * from t where k = 5000 order by c;
create index t_k_c on t (k, c);
analyze t;
\echo '--- (k) + (k, c)'
explain (analyze, buffers, costs off) select * from t where k = 1 order by c;
explain (analyze, buffers, costs off) select * from t where k = 2 order by c;
explain (analyze, buffers, costs off) select * from t where k = 5000 order by c;
