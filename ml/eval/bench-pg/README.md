# pAIr 진단 결과 실측 (PostgreSQL 16)

`pAIr` 마이그레이션을 적용한 임시 DB에 가짜 데이터를 넣고, QuerySentinel이 권한 인덱스를 `EXPLAIN (ANALYZE, BUFFERS)`로
추가 전후에 쟀다. 2026-12-26.

## 다시 돌리기

```bash
PAIR=/c/dev/pAIr/pAIr-back QS_BENCH=qs-pair-bench-new bash run.sh   # 새 컨테이너, 약 10분, 디스크 약 8GB
python measure.py 23 J2                                              # 일부 항목만 다시
```

| 파일 | 내용 |
|---|---|
| `diag5.json` | 수정 전 QuerySentinel의 진단 결과 102건. 쿼리에 넣을 값을 찾는 데도 쓴다 |
| `diag6.json`, `diag7.json` | 2026-12-27 규칙 수정 전후의 진단 결과. `measure.py`의 입력(`DIAG`, 기본 `diag7.json`) |
| `holdout.py` | 벤치에 없는 스키마로 규칙을 확인하는 별도 사례 |
| `gen.py`, `fix.sql` | 데이터 생성과 분포 보정 |
| `measure.py` | 항목별 쿼리 값, 전후 측정, 판정 기준 |
| `results.md`, `results.json` | `diag7.json`의 측정 결과 |
| `judgment-before-run.md` | 도구를 돌리기 전에 사람이 낸 판정 |
| `sort_without_limit.sql` | `LIMIT` 없는 정렬에 정렬 인덱스가 쓰이는지 보는 대조 실험 |

## 항목별 결과 (도구의 `CREATE INDEX` 86건)

| 종류 | 건수 | 효과 있음 | 그중 1ms 미만 | 작음(1.3~2배) | 없음 |
|---|---|---|---|---|---|
| `REFERENCE_WITHOUT_INDEX` | 9 | 9 | 0 | 0 | 0 |
| `MISSING_INDEX` | 34 | 26 | 3 | 2 | 6 |
| `PARTIAL_INDEX` | 14 | 4 | 3 | 4 | 6 |
| `SORT_WITHOUT_INDEX` | 29 | 2 | 2 | 1 | 26 |

미측정은 0건이다. 인덱스를 만들지 않는 13건(`FUNCTION_ON_COLUMN`, `VARIABLE_OFFSET` 등)은 재지 않았다. `DROP INDEX` 3건은
측정하지 않고 `pg_indexes`로 같은 컬럼으로 시작하는 유니크 인덱스가 있음을 확인했다.

## 효과 없는 권장을 줄인 뒤 (2026-12-27)

아래 표의 "전"은 규칙을 고치기 직전 main(435131b)으로 다시 진단해 잰 값이다(`diag6.json`). "후"는 고친 코드의
진단(`diag7.json`)이고 `results.json`, `results.md`가 이 결과다. 같은 컨테이너와 데이터로 쟀다. 위의 "항목별 결과" 표는 2026-12-26의 값이다.

| 효과 있음/측정한 권장 | 전 | 후 |
|---|---|---|
| `REFERENCE_WITHOUT_INDEX` | 9/9 | 9/9 |
| `MISSING_INDEX` | 29/39 | 29/38 |
| `PARTIAL_INDEX` | 5/19 | 1/3 |
| `SORT_WITHOUT_INDEX` | 0/1 | 0/1 |
| 합계(1ms 미만 포함) | 43/68 | 39/51 |
| 그중 1ms 넘게 아낀 것 | 35 | 35 (같은 DDL) |

- 빠진 것: ID 컬럼 인덱스가 이미 있는데 컬럼을 덧붙이던 권장, 지우지 않음(`deleted_at IS NULL`) 조건만의 권장.
- 잃은 것: 효과가 1ms 미만이던 4건.
- 두 진단 모두 `chunks` 1건은 마이그레이션에 테이블이 없어 재지 못했다.
- 규칙은 이 벤치를 보고 만들었다. 그래서 다른 스키마의 사례를 `holdout.py`로 따로 쟀다(`QS_BENCH=이름 python holdout.py`).

| 별도 사례 | 권장 | 시간(ms) 전→후 |
|---|---|---|
| ID 하나에 3건, 컬럼 덧붙이기 | 안 함 | 0.02 → 0.02 |
| ID 하나에 3만 건, 행 수를 앎 | 함 | 51.47 → 1.52 |
| ID 하나에 3만 건, 행 수를 모름 | 안 함(놓침) | 50.41 → 1.58 |
| 값 종류가 적은 인덱스에 덧붙이기 | 함 | 74.62 → 0.09 |
| 지우지 않음 조건만 | 안 함 | 389.36 → 390.85 |

## 사람 판정과 도구 판정

| 판정 | 시간(ms) 전→후 | 결과 |
|---|---|---|
| J1 `users lower(email)` | 53 → 7.6 | 맞음. 도구도 지적했지만 DDL은 없음 |
| J2 `company_invites lower(email)` | 15.8 → 0.02 | 맞음. 도구가 함께 낸 `accepted_at` 인덱스는 14.5 → 5.8 |
| J3 `attempts` 진행 중 상태 부분 인덱스 | 72 → 0.6 | 맞음. 도구의 `(status, attempt_id)`도 효과는 같음. 크기는 0.95MB 대 30MB |
| J4 `proctor_events(received_at)` | 156 → 8.3 | 맞음. 도구는 이 쿼리를 해석하지 못함 |
| J5 `company_invites(company_id)` | 8.7 → 0.06 | 맞음. 도구도 같음 |
| J6 `exam_participants(last_seen_at)` | 인덱스를 안 씀 | 틀림. 도구의 77번도 같이 틀림 |

## 한계

- 데이터는 가짜다. 값이 대부분 균등하게 퍼져 있고 컬럼 사이의 상관관계가 없다. 키당 행 수가 작아(예: 응시당 이벤트 2건 안팎)
  그룹 안 정렬의 비용이 실제보다 작게 나올 수 있다.
- CHECK와 FK 제약을 지웠다. CHECK가 없는 문자열 컬럼은 `fix.sql`에서 값 종류를 손으로 정했고, 실제 값과 다를 수 있다.
  `document_chunks`와 `rubric_items`는 비어 있다(대상 항목 없음).
- 각 항목은 `places[0]`의 쿼리 하나를 값 한 벌로 쟀다. `?`의 값은 `measure.py`에서 정했다.
- `jit=off`, 첫 실행을 버린 5회의 중앙값. 다른 컨테이너가 함께 돌던 PC라 시간은 흔들린다. 두 번 실행에서 판정이 바뀐 8건은
  모두 경계선 항목이었다.
- 인덱스를 하나씩만 재서, 서로 겹치는 인덱스를 함께 만들 때의 효과와 쓰기 비용은 모른다(크기만 기록).
- MySQL은 재지 않았다.
