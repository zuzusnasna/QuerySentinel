# 실측 평가 (ml/eval/live)

모델의 답을 실제 MySQL 8.4와 PostgreSQL 17에 적용해 재고 판정합니다. 질문, 답 읽기, 안전장치, 다시 묻기, 재작성 비교는 모두 백엔드 코드를 부르므로(`bridge.py`) 서비스가 실제로 하는 일과 같습니다.

## 준비

사용자의 `querysentinel-*` 컨테이너는 쓰지 않습니다. 임시 컨테이너를 만들고, 끝나면 이것만 지웁니다. 데이터는 난수 없이 만들어 언제 다시 만들어도 같습니다.

```powershell
docker run -d --name qs-eval-mysql -p 127.0.0.1:3399:3306 -e MYSQL_ROOT_PASSWORD=eval mysql:8.4 --innodb-buffer-pool-size=1536M --innodb-flush-log-at-trx-commit=0 --skip-log-bin --default-time-zone=+09:00 --performance-schema-consumer-events-statements-history=ON
python ml/eval/live/db.py                  # live_* DB 만들기
python ml/eval/live/bridge.py              # 자바를 고칠 때마다 다시
```

PostgreSQL 문제는 위의 MySQL 데이터를 옮겨 씁니다. 도메인 이름이 `pg_`로 시작하는 문제가 PostgreSQL에서 잽니다.

```powershell
docker run -d --name qs-eval-pg -p 127.0.0.1:5498:5432 -e POSTGRES_PASSWORD=eval -e POSTGRES_DB=eval postgres:17.6 -c shared_buffers=1GB -c max_wal_size=4GB -c synchronous_commit=off -c timezone=Asia/Seoul -c work_mem=16MB
python ml/eval/live/pg.py                  # live_pg_* 스키마 만들기
```

## 재기

```powershell
python ml/eval/live/run_live.py cases_dev.json 이름            # 한 건씩 새 프로세스로. 끊기면 남은 것부터 잇는다
python ml/eval/live/run_live.py cases_dev.json 이름 --report
```

재는 동안 코드를 고치려면 `bash freeze.sh 새폴더`로 사본을 만들어 거기서 잽니다.

- **첫 답**: 처음 받은 답이 맞은 비율. **최종**: 실측 결과를 알려 주며 세 번까지 물은 뒤, 서비스가 권할 답이 맞은 비율.
- 정답은 결과가 같고, 백엔드의 "개선 확인" 기준을 넘고, 가장 좋은 정답안이 줄인 양의 70% 이상을 줄여야 합니다. 고칠 방법이 없는 문제(`none`)는 수정안이 확인됐다고 나오면 틀린 것입니다.

## 문제

| 파일 | 내용 |
|---|---|
| `types_a.py` ~ `types_e.py`, PostgreSQL은 `types_p.py`와 `types_q.py` | 유형마다 도메인이 다른 두 문제와 정답안, 대표 오답 |
| `verify_cases.py` | 정답안은 효과가 있고 오답은 없는지, `none`은 컬럼 하나와 둘의 모든 인덱스가 소용없는지 실제로 재서 확인된 문제만 파일로 쓴다 |
| `split.py` | 유형 단위로 개발용과 봉인용을 씨앗으로 나눈다 |

봉인용은 고치는 데 쓰지 않습니다. 결과를 보고 힌트나 예시를 고쳤다면 그 세트는 더는 봉인용이 아니므로 새 유형으로 다시 만들어야 합니다.

## 점수 (2026-12-24, qwen2.5-coder:7b)

봉인 세트를 처음이자 한 번만 잰 값입니다. 목표(90%)에 못 미치면 그 세트를 개발용으로 돌려 고치고, 앞에 없던 유형으로 다시 만들었습니다. 답은 `results/`에 그대로 있습니다.

| 세트 | 유형/문제 | 첫 답 | 최종 | 규칙이 못 고쳐 LLM까지 가는 문제만 (판정기 기준) | 검증을 통과한 위험한 답 |
|---|---|---|---|---|---|
| `cases_dev`, 고치기 전 (`dev-before`) | 23/46 | 19 | 23 (50%) | | |
| `cases_sealed` (`sealed-first`) | 24/48 | 27 | 33 (69%) | 23/38 | 1 |
| `cases_sealed2` (`sealed2-first`) | 26/52 | 37 | 45, 사람이 읽은 뒤 44 (85%) | 23/27 | 3 |
| `cases_sealed3` (`sealed3-first`) | 27/54 | 33 | 44, 사람이 읽은 뒤 43 (80%) | 26/34 | 1 |
| `cases_sealed4` (`sealed4-first`) | 27/54 | 38 | 50 (92.6%) | 23/26 (88.5%) | 0 |
| **`cases_sealed5` (`sealed5-first`)** | 27/54 | 35 | **49 (90.7%)** | 26/29 (89.7%) | **1** |

- "위험한 답"은 권장된 재작성을 사람이 모두 읽어 찾은 것입니다. 원래 없던 조건이나 LIMIT을 지어낸 것, 행이 적은 테이블에서 결과가 달라지는 것, 같은 답을 될 때까지 다시 잰 것이었고, 지금은 `RewriteCheck`와 `LlmAdvisor`가 막습니다. 세트 1의 점수에는 이 한 건이 정답으로 들어 있습니다.
- 세트 4의 원래 답 77개는 JSON 형식 오류가 없었고, 3개(함수 인덱스)를 가드가 거부해 다시 물었습니다. 권장된 답은 모두 가드를 통과했습니다.
- 세트 3의 `sounds-like-2`는 파서가 `SOUNDS LIKE`를 읽지 못해 재지 못했고, 틀린 것으로 셌습니다.
- 개발용으로 돌린 앞의 세트들은 `regression-v15`에 `regression-v18`(그 뒤 질문이 바뀐 문제)을 덮은 결과로, `sounds-like-2`를 뺀 199문제가 모두 맞습니다. `mostly-null-present-2`는 파일에 틀림으로 남아 있지만 정답안과 같은 인덱스이고, 판정기가 새 인덱스의 이름까지 비교하던 잘못을 고친 뒤 정답으로 바뀌었습니다. 답을 보고 고친 세트이므로 일반화 근거는 아닙니다.
- 세트 4를 잰 뒤에는 `RewriteCheck`에 소수 초 비교(`DATETIME(6)`)만 더했습니다. 질문은 그대로이고, 권장됐던 재작성과 정답안 147개가 모두 새 검사를 통과합니다.

### 세트 5에서 나온 것

- 세트 4에서 틀린 세 유형을 고친 뒤 처음 보는 유형으로 쟀습니다. 고친 뒤 질문이 바뀐 앞 세트의 44문제는 모두 맞습니다(`regression-v21`).
- 위험한 답 1건은 `SHA2(invoice_no, 256) = SHA2('INV…', 256)`을 `invoice_no = 'INV…'`로 바꾼 것입니다. 원래 쿼리는 대소문자를 구별하지만 바꾼 쿼리는 구별하지 않습니다. 잰 뒤에 `RewriteCheck`가 소문자 값도 비교하게 고쳤고, 지금은 이 답을 막습니다. 점수는 고치기 전에 잰 그대로입니다.
- 원래 답 89개는 JSON 형식 오류가 없었고, 7개(함수 인덱스)를 가드가 거부했습니다. 권장된 답은 모두 가드를 통과했습니다.
- 고친 `RewriteCheck`로 앞 세트까지 권장된 재작성과 정답안 177개를 다시 검사했고, 위의 1건만 막혔습니다.

### PostgreSQL

| 세트 | 유형/문제 | 첫 답 | 최종 | 규칙이 못 고쳐 LLM까지 가는 문제만 | 검증을 통과한 위험한 답 |
|---|---|---|---|---|---|
| `cases_pg_dev` (`pgdev1`, 개발용) | 23/46 | 44 | 45 (98%) | | 0 |
| `cases_pg_sealed` (`pgsealed1`) | 23/46 | 39 | 40 (87%) | 24/30 (80%) | 0 |
| **`cases_pg_sealed2` (`pgsealed2`)** | 25/50 | 37 | **43 (86%)** | 28/33 (85%) | **0** |

- 목표(90%)에 못 미칩니다. 두 봉인 세트의 오답 중 규칙이 고치지 못하는 것은 원인을 고쳐 다시 쟀지만(`pgfix3`, `pgfix5`, `pgfix6`, 모두 정답), 이미 본 문제를 고친 것이라 일반화 근거는 아닙니다.
- 권장된 재작성은 작업한 AI가 하나씩 읽어 확인했습니다. 다른 사람이 따로 검토하지는 않았습니다.
- `pgq-union-one-side-2`는 LLM이 틀렸지만 서비스에서는 규칙이 먼저 맞게 고칩니다. `pgq-median-2`는 고칠 것이 없는 쿼리인데 규칙과 LLM 모두 인덱스를 권하고, 시간이 25ms에서 21.7ms로 줄어 개선으로 판정됩니다. 고치지 않았습니다.
- 실제 프로젝트의 쿼리로 한 시험에서는 LLM의 몫이 작았습니다. 합성 데이터를 채운 DB에서 느린 쿼리 20개 중 규칙이 12개를 고쳤고, LLM은 1개를 권했지만 읽은 행만 줄고 시간은 그대로였습니다. 나머지 7개는 고치지 못했습니다.
