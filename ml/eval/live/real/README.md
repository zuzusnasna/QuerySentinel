# 실서비스 모양 느린 쿼리 평가 (ml/eval/live/real)

Hibernate/JPA, MyBatis, QueryDSL이 만드는 모양의 쿼리를 MySQL 8.4와 PostgreSQL 17.6에서 재어, 실제로 느리고(20ms 이상) 결과가 같으면서 2배 이상 빠른 정답안이 확인된 것만 문제로 씁니다.

| 세트 | 도메인 | 파일 | 용도 |
|---|---|---|---|
| 개발용 | mall(주문·결제), forum(게시판·알림) | `problems_dev.py` → `cases_dev.json` | 규칙을 고칠 때 봐도 됨 |
| 개발용(1회차 봉인) | ride(예약·운행), saas(다중 테넌트) | `holdout/` | 한 번 쓴 봉인 세트. 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(2회차 봉인) | hotel, lms, bank, wms | `holdout2/` | 한 번 쓴 봉인 세트. 이제 규칙을 고칠 때 봐도 됨 |
| 개발용 | lending(여신) | `problems_dev2.py` | 규칙을 고칠 때 봐도 됨. 실측 확인 25문제 |
| 개발용(4회차 봉인) | library, air, estate, energy, corebank, cardpay, fds, broker | `holdout4/` | 한 번 쓴 봉인 세트. 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(5회차 봉인) | insurance, remit, pension, voucher, parking, factory, ads, gym | `holdout5/` | 한 번 쓴 봉인 세트. 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(6회차 봉인) | acquire, installment, treasury, claims, messenger, civil, recruit, rental | `holdout6/` | 한 번 쓴 봉인 세트(255문제·434건). 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(7회차 봉인) | payroll, custody, invoice, p2p, lab, harbor, farm, cinema | `holdout7/` | 한 번 쓴 봉인 세트(263문제·443건). 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(8회차 봉인) | ledger, fund, levy, leasing, pharmacy, helpdesk, vod, evcharge | `holdout8/` | 한 번 쓴 봉인 세트(250문제·424건). 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(9회차 봉인) | budget, surety, wallet, ipo, repair, blood, waste, league | `holdout9/` | 한 번 쓴 봉인 세트(287문제·486건). 이제 규칙을 고칠 때 봐도 됨 |
| 개발용(3회차 봉인) | hr, telco, delivery, game | `holdout3/` | 한 번 쓴 봉인 세트. 이제 규칙을 고칠 때 봐도 됨 |

봉인용은 커밋한 상태로 동결합니다. 점수를 재는 데 쓴 세트는 다음 회차에 개발용으로 넘기고 새 봉인 세트를 만듭니다. 내용을 보고 규칙을 고쳤다면 더는 봉인용이 아닙니다.

## 다시 재기

`ml/eval/live/`에서 실행합니다. 임시 컨테이너만 씁니다(`querysentinel-*`은 쓰지 않음).

```powershell
docker run -d --name qs-real-mysql -p 127.0.0.1:3397:3306 -e MYSQL_ROOT_PASSWORD=eval mysql:8.4 --innodb-buffer-pool-size=2G --innodb-flush-log-at-trx-commit=0 --skip-log-bin --default-time-zone=+09:00 --performance-schema-consumer-events-statements-history=ON
docker run -d --name qs-real-pg --shm-size=1g -p 127.0.0.1:5497:5432 -e POSTGRES_PASSWORD=eval -e POSTGRES_DB=eval postgres:17.6 -c shared_buffers=1GB -c max_wal_size=4GB -c synchronous_commit=off -c timezone=Asia/Seoul -c work_mem=16MB
$env:QS_EVAL_MYSQL="qs-real-mysql"; $env:QS_EVAL_MYSQL_PORT="3397"; $env:QS_EVAL_PG="qs-real-pg"; $env:QS_EVAL_PG_PORT="5497"
python bridge.py
python real/load.py mall forum ride saas
python run_rules.py real-base-dev real/cases_dev.json
python run_rules.py real-base-hold real/holdout/cases_hold.json
python run_rules.py real-base-dev --report
python real/load.py hotel lms bank wms
docker exec qs-real-pg psql -U postgres -d eval -c "alter system set dynamic_shared_memory_type='mmap'"; docker restart qs-real-pg
python run_rules.py real-h2 real/holdout2/cases_hold2.json
python real/load.py hr telco delivery game
python run_rules.py real-h3 real/holdout3/cases_hold3.json
python run_rules.py real-h4 real/holdout4/cases_hold4.json
python run_rules.py real-h5 real/holdout5/cases_hold5.json
python run_rules.py real-h6 real/holdout6/cases_hold6.json
python run_rules.py real-h7 real/holdout7/cases_hold7.json
python run_rules.py real-h8 real/holdout8/cases_hold8.json
python run_rules.py real-h9 real/holdout9/cases_hold9.json
python run_rules.py real-h4-next real/holdout4/cases_hold4.json --reuse real-h4   # 수정안이 같은 문제는 다시 재지 않음
python run_rules.py real-h4-next real/holdout4/cases_hold4.json --reuse-unchanged-sql real-h4   # 결과 비교 코드가 바뀐 때: 재작성 안이 있던 문제는 다시 잼
```

회차를 잴 때는 새 버전을 먼저 전부 재고, 이전 버전 기준선은 그 결과를 기준으로 수정안이 다른 문제와 재작성이 있는 문제만 잽니다. 결과 다름 0건을 먼저 확인할 수 있습니다. 측정 중에는 빌드·테스트를 돌리지 않고 측정을 병렬로 돌리지 않습니다.

문제를 고쳤을 때만 `python real/verify.py problems_dev cases_dev.json`, `python real/verify.py problems_hold holdout/cases_hold.json`, `python real/verify.py problems_hold2 holdout2/cases_hold2.json`, `python real/verify.py problems_hold3 holdout3/cases_hold3.json`, `python real/verify.py problems_hold4 holdout4/cases_hold4.json`, `python real/verify.py problems_hold5 holdout5/cases_hold5.json`, `python real/verify.py problems_dev2 cases_dev2.json`으로 다시 만듭니다.

## 판정

`run_rules.py` 그대로입니다. 규칙이 낸 수정안을 모두 적용해 재고, 결과가 같고 개선이 확인되며 가장 좋은 정답안이 줄인 양의 70% 이상을 줄이면 해결로 셉니다.

## 기준값

아래 `BASELINE.md`에 있습니다.

## 유형 참고

문제와 데이터는 직접 작성했고 남의 쿼리를 옮기지 않았습니다. 유형은 널리 알려진 ORM·SQL 성능 문제를 바탕으로 했으며, 깊은 OFFSET은 [Use The Index, Luke – No Offset](https://use-the-index-luke.com/no-offset)을 확인했습니다. 나머지 유형은 작성자의 일반 지식이며 따로 출처를 확인하지 않았습니다. pAIr의 SQL은 옮기지 않았습니다.

## 한계

- 데이터는 가짜이고 컬럼 사이 상관관계가 거의 없습니다. 편중은 거듭제곱 분포 하나뿐입니다.
- 외래 키 제약, 긴 트랜잭션, 동시 부하, 차가운 캐시는 없습니다. 쓰기 비용은 재지 않습니다.
- 20ms 문턱은 이 PC 기준입니다. PostgreSQL은 병렬 스캔이 빨라 같은 문제가 MySQL에서만 남은 경우가 많습니다.
- 정답안은 작성자가 생각한 것 가운데 가장 빠른 것입니다. 더 좋은 안이 있으면 70% 기준이 느슨한 셈입니다.
- 작성자는 이전 작업에서 인덱스 규칙 코드 일부(`StaticReview`, `IndexRule`, `TableUsage`)와 그 시험을 읽었고, 규칙 세션의 메모도 보았습니다. 봉인용이 규칙을 전혀 모르는 사람이 만든 것은 아닙니다. 문제는 규칙이 고칠 수 있는지로 고르지 않았습니다.
- 첫 실측에서 문제를 걸러낸 뒤, 빠르거나 0행이던 것은 상수를 바꾸고 문제를 더했습니다. 규칙 결과를 보기 전입니다.
