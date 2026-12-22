# QuerySentinel 1차 완성 구현 계획

> **진행 상황 (2026-12-22)**: M4(로컬 LLM)를 빼고 M0~M3, M5, M6을 구현했다. D1·D2·D4·D5는 추천안대로 정했다. 계획과 달라진 점은 아래와 같고, 나머지 본문은 처음 계획 그대로다.
>
> - 수정안은 LLM 대신 `advisor`의 규칙 엔진이 만든다. `suggestion`에는 `model`·`prompt`·`raw_response` 대신 `rule_code`가 있고, `statement`는 `ddl`과 `rewritten_sql`로 나눴다(재작성에 인덱스가 함께 필요한 경우가 있어서).
> - 규칙 분석은 즉시 끝나므로 `POST /queries/{id}/suggestions`는 동기 응답이다. 검증만 비동기다.
> - 측정은 `EXPLAIN FORMAT=JSON` 대신 표 형식과 `EXPLAIN ANALYZE`를 쓰고, 시간과 행 수는 `performance_schema`에서 읽는다. 측정 시점의 인덱스도 저장해 사라진 인덱스를 찾는다.
> - 행 수 배율은 현재 조회 행 수가 100행 이상일 때만 본다(1행 → 3행 같은 변화를 실패로 보지 않기 위해).
> - 샘플 쿼리는 `sample-app/register-queries.mjs`로 등록하고, 데모 순서는 README에 있다. 별도 API 계약·데모 문서는 만들지 않았다.
> - 계획에 없던 기능을 더했다: 점검 추이, 상태 필터·검색, 인덱스 수정안이 다른 감시 쿼리에 주는 영향과 인덱스 크기, 중복 인덱스 점검, Markdown 리포트 복사.
> - 실서비스에서 쓸 수 있도록 더한 것: 사람별 계정과 네 가지 권한, 팀별 데이터와 감시 DB 분리, SSO(OpenID Connect), 작업 기록, 서버 여러 대 운영, CSRF 보호, 정기 점검과 Slack 알림, 이력 보관 기간, 배포 이미지, 스테이징 DB 연결 설정.
> - 예측과 검증을 더 자세히 했다: 파라미터 여러 세트, 평소 오차를 반영한 판정, 예상 행 수와 실측 비교, 쓰기 비용, 되돌리는 DDL, 스키마 변경·데이터 증가 시험, OR와 상관 서브쿼리 규칙.

## Context

QuerySentinel은 쿼리 성능 회귀를 잡고(정상/경고/실패), 로컬 LLM이 EXPLAIN 근거로 실행 가능한 수정안을 내며, 격리된 샌드박스 DB에서 적용·재측정해 실측 개선 폭을 보여주는 대시보드다. 현재 코드는 `BackendApplication` 한 개와 Vite 기본 템플릿, `docker/docker-compose.yml`(도구 DB 3308, 샌드박스 DB 3309, 선택형 Ollama)뿐이다. 의도 문서(`docs/intent/query-regression-platform.md`)의 범위와 "하지 않을 것"은 그대로 따른다. 이 문서는 계획만 담고 코드는 쓰지 않는다.

**1차 완성 기준(데모)**: 샘플 앱에서 인덱스를 지운다 → 대시보드 요약에 '실패' → 쿼리 상세에서 전후 비교(실행 계획·시간·조회 행 수) → 로컬 LLM 수정안(DDL/쿼리, 이유, 예상 개선 폭, EXPLAIN 근거) → 샌드박스 적용 후 실측 재측정 결과 표시.

## 전제와 설계 결정 (기존 결정을 뒤집지 않는 범위의 구체화)

- **샘플 앱 형태**: 1차에서는 `sample-app/`에 스키마+시드 SQL(수십만 행), 감시 대상 쿼리 목록, `drop-index.sql` / `restore-index.sql` 스크립트를 둔다. 별도 서버 앱은 만들지 않는다(데모에 필요한 건 "인덱스를 지우는 행위"뿐).
- **DB 접근 분리**: 도구 DB는 JPA(기본 DataSource). 측정 대상·샌드박스는 JPA를 쓰지 않고 별도 DataSource + `JdbcTemplate`로 SQL을 직접 실행한다. 측정 대상 계정은 `SELECT` 전용이다.
- **측정 방식**: `EXPLAIN FORMAT=JSON`(계획) + `EXPLAIN ANALYZE`(실행 시간·실제 행 수, MySQL 8.4 지원) + 워밍업 1회 후 N회(기본 5) 실행한 중앙값. 조회 행 수는 `performance_schema.events_statements_history`의 `ROWS_EXAMINED`를 우선 사용한다(M2 초반 스파이크로 확인, 안 되면 EXPLAIN ANALYZE의 actual rows로 대체).
- **측정 대상과 샌드박스 분리(제안)**: 3309 인스턴스의 `sample` 스키마가 측정 대상(샘플 앱 DB)이다. 샌드박스 검증은 쿼리가 참조하는 테이블만 `sandbox_<검증ID>` 임시 스키마로 복제(`CREATE TABLE LIKE` + `INSERT SELECT`)해 거기서만 DDL을 적용하고 끝나면 `DROP`한다. 대상 스키마는 절대 건드리지 않는다. (결정 D4 참조)
- **스키마 관리**: 도구 DB는 Flyway로 마이그레이션한다(2명이 엔티티를 동시에 바꿀 때 `ddl-auto`는 충돌·유실 위험). 추가 의존성은 `flyway-core`, `flyway-mysql` 정도다.
- **API 계약 먼저**: M0에서 DTO/JSON 예시를 확정해 프론트가 백엔드 완성 전에 목(mock)으로 진행할 수 있게 한다.

## 백엔드 패키지 구조 (`backend/src/main/java/com/querysentinel/`)

| 패키지 | 책임 |
|---|---|
| `common` | `ApiError`/예외 핸들러, DataSource 설정(`ToolDbConfig`, `TargetDbConfig`, `SandboxDbConfig`), `QsProperties`(임계값·LLM·측정 설정) |
| `query` | 감시 쿼리 등록/조회/삭제. SQL 검증(단일 `SELECT`만 허용) |
| `measure` | `QueryMeasurer`(EXPLAIN/ANALYZE/시간/행 수), `ExplainParser`(접근 유형·사용 키·rows 추출), baseline 저장 |
| `judge` | `RegressionJudge`(baseline vs current → OK/WARN/FAIL + 사유), 임계값 정책 |
| `advisor` | `OllamaClient`, `PromptBuilder`(스키마+인덱스+EXPLAIN+통계 수집), `SuggestionParser`(JSON 스키마 검증), `SuggestionGuard`(DDL 안전장치) |
| `sandbox` | `SchemaCloner`, `SuggestionVerifier`(복제→적용→전후 재측정→결과 동등성 확인→정리) |
| `dashboard` | 요약/상세 조회용 읽기 전용 서비스·DTO |
| `dataset` | 검증 결과를 JSONL로 내보내기(파인튜닝용 적재, 학습은 안 함) |

레이어는 각 패키지 안에서 `*Controller` / `*Service` / `*Repository` / `domain`(엔티티) / `dto`로 나눈다. 패키지 간 호출은 service 인터페이스만 사용한다.

## 도구 DB 엔티티 (Flyway로 생성)

- `monitored_query`: id, name, sql_text, params_json(바인딩 값), target_schema, active, created_at
- `measurement`: id, query_id, kind(`BASELINE`/`CURRENT`/`SANDBOX_BEFORE`/`SANDBOX_AFTER`), verification_id(nullable), exec_time_ms(중앙값), rows_examined, rows_returned, access_summary(예: `orders: ALL`), explain_json, sample_count, measured_at
- `check_result`: id, query_id, baseline_id, current_id, status(`OK`/`WARN`/`FAIL`), reasons_json, time_ratio, rows_ratio, plan_changed, checked_at
- `suggestion`: id, query_id, check_result_id, model, type(`INDEX`/`REWRITE`/`CACHE`), statement(실행할 DDL/쿼리; CACHE는 null), rationale, expected_improvement, evidence_json(EXPLAIN 근거 인용), guard_status(`PASSED`/`REJECTED`), guard_reason, raw_response, prompt, created_at
- `verification`: id, suggestion_id, status(`VERIFIED`/`NO_IMPROVEMENT`/`FAILED`/`SKIPPED`), before_measurement_id, after_measurement_id, time_improvement_pct, rows_improvement_pct, result_equivalent(재작성 시), error, verified_at

학습 데이터는 별도 테이블 없이 `monitored_query` + `measurement` + `suggestion` + `verification` 조인을 `dataset`에서 JSONL로 export한다. 그래서 `prompt`/`raw_response`를 반드시 저장한다.

## REST API (`/api`, 포트 8081)

| 메서드 | 경로 | 설명 |
|---|---|---|
| POST | `/queries` | 감시 쿼리 등록(검증 후 저장) |
| GET | `/queries` / `/queries/{id}` | 목록(최신 상태 포함) / 상세 |
| DELETE | `/queries/{id}` | 비활성화 |
| POST | `/queries/{id}/baseline` | 현재 상태를 기준으로 측정·저장 |
| POST | `/queries/{id}/check` | 현재 측정 → 판정 → `check_result` 반환 |
| POST | `/checks/run` | 전체 쿼리 일괄 점검 (대시보드 "다시 점검" 버튼) |
| GET | `/dashboard/summary` | 정상/경고/실패 건수 + 쿼리별 최신 상태 |
| GET | `/queries/{id}/comparison` | baseline vs 최신 측정 전후 비교(계획, 시간, 행 수) |
| POST | `/queries/{id}/suggestions` | LLM 수정안 생성(비동기 가능: 202 + 폴링) |
| GET | `/queries/{id}/suggestions` | 수정안 목록 + 검증 결과 |
| POST | `/suggestions/{id}/verify` | 샌드박스 적용·재측정 실행 (사람이 버튼으로 누름) |
| GET | `/verifications/{id}` | 검증 결과(전후 측정, 개선 폭) |
| GET | `/dataset/export` | JSONL 내보내기 |
| GET | `/health/dependencies` | 대상 DB / 샌드박스 / Ollama 연결 상태 |

LLM 호출과 검증은 수 초~수십 초 걸리므로 `suggestions`/`verify`는 작업 상태(`PENDING/RUNNING/DONE/FAILED`)를 두고 프론트가 폴링한다.

## 프론트 화면 (React 19 + Vite, `frontend/src/`)

추가 라이브러리는 `react-router`, `@tanstack/react-query` 정도로 제한한다(차트 라이브러리는 막대 비교가 필요해지면 그때).

1. **대시보드 (`/`)**: 상단 요약 카드(정상/경고/실패 개수, 실패는 빨강) + 쿼리 표(이름, 상태 배지, 시간 변화율, 마지막 점검 시각) + "다시 점검" 버튼.
2. **쿼리 상세 (`/queries/:id`)**: ① 전후 비교(좌 baseline / 우 현재: 시간·조회 행 수 수치, 실행 계획 나란히 보기, 바뀐 부분 강조) ② "수정안 생성" 버튼 → 수정안 카드(유형, 실행할 SQL 코드블록, 이유, EXPLAIN 근거, 예상 개선 폭, 안전장치 통과 여부) ③ "샌드박스에서 검증" 버튼 → 실측 결과(전후 시간·행 수·계획, 실제 개선 %)를 카드에 병기. Redis 캐싱 수정안은 "검증 불가(근거 설명만)" 표시.
3. **쿼리 관리 (`/queries`)**: 등록 폼(이름, SQL, 파라미터), 목록, 기준 재측정 버튼.
4. **상태 표시줄**: DB/Ollama 연결 상태(`/health/dependencies`).

## 아직 정해지지 않은 항목: 선택지와 추천, 결정 시점

| # | 항목 | 선택지 | 추천 | 늦어도 결정할 때 |
|---|---|---|---|---|
| D1 | 쿼리 수집 방식 | (a) 직접 등록(REST/화면, 샘플 쿼리는 시드로 자동 등록) (b) 테스트 중 수집(JDBC 프록시/에이전트, `performance_schema` digest) (c) 슬로우 로그 파싱 | **(a)**. 1차 데모에 충분하고 (b)(c)는 파라미터 복원·노이즈 문제가 커서 2차 이후. 등록 API를 수집기도 호출할 수 있는 형태로 두면 확장 가능 | **M1 시작 전** |
| D2 | 경고/실패 임계값 | (a) 시간 배율만 (b) 시간+행 수 배율+계획 악화 복합 (c) 통계적 판정 | **(b)**. 기본값: 시간 ≥1.5배 경고 / ≥3배 실패, 조회 행 수 동일 기준, 접근 유형이 `ref/range/eq_ref → ALL`로 악화되면 즉시 실패. baseline이 5ms 미만이면 노이즈로 보고 시간 기준 무시. 값은 `application.properties` 설정으로 빼서 쿼리별 override 여지를 둠 | **M2 시작 전** |
| D3 | 로컬 LLM 모델·실행 방식 | 실행: Ollama(compose profile `llm`) vs llama.cpp 직접 vs vLLM. 모델: qwen2.5-coder 7B/14B, llama3.1 8B, deepseek-coder-v2 16B | 실행은 **Ollama 유지**(이미 compose에 있음, REST로 단순). 모델은 **`qwen2.5-coder:7b`로 시작**, VRAM/RAM이 되면 14B 비교. 모델명은 설정값, 응답은 JSON 구조화 출력(`format`) + `temperature=0` | **M4 시작 전**(M0에서 두 모델을 PC에서 1회 돌려 보고 속도 확인) |
| D4 | 대상 DB와 샌드박스 분리 방식 | (a) 같은 인스턴스(3309)에 `sample`(대상) + 검증마다 임시 스키마 복제 (b) 대상용 인스턴스 추가(3310) (c) 대상=샌드박스 같은 DB | **(a)**. compose 변경 없이 되고 대상 DB는 SELECT 전용이라 안전. `qs_sandbox`에 임시 스키마 생성 권한만 부여. 테이블이 커서 복제가 느리면 (b)+볼륨 복제로 전환 | **M1 시작 전**(대상 DataSource 설계에 영향), 복제 방식 세부는 M5 전 |
| D5 | 마이그레이션 도구 | Flyway vs `ddl-auto` | **Flyway** | **M0** |

## 마일스톤

각 단계 끝에 "눈으로 확인" 항목이 있고, 앞 단계 결과 위에서만 다음 단계를 진행한다.

### M0. 기반과 계약 (약 2~3일)
- 두 DataSource 설정, Flyway 도입과 V1 스키마(엔티티 전부), 예외 처리 공통 틀, `/health/dependencies`, API DTO/JSON 계약 문서(`docs/api-contract.md`), 프론트 라우팅·API 클라이언트 뼈대(목 데이터 모드).
- 샘플 앱 시드: 테이블 3~4개(users/orders/order_items/products), 수십만 행, 쿼리 5~8개, `drop-index.sql`/`restore-index.sql`.
- D5 결정, D3용 모델 속도 점검.
- **확인**: `docker compose up` 후 `/api/health/dependencies`가 도구 DB·샌드박스 DB·(선택)Ollama 모두 `UP`. 프론트가 뜨고 목 데이터로 빈 대시보드가 보인다. 샘플 DB에 데이터가 들어 있다.

### M1. 쿼리 등록 + baseline 측정 (약 3~4일)
- D1, D4 결정 반영. 등록 시 SQL 검증(단일 `SELECT`만), `QueryMeasurer`/`ExplainParser`, baseline 저장.
- **확인**: 시드 쿼리가 등록되고, `POST /queries/{id}/baseline` 후 `GET`으로 EXPLAIN 요약·시간·조회 행 수가 반환된다. 쿼리 관리 화면에서 같은 값이 보인다.

### M2. 현재 측정 + 판정 (약 3~4일)
- D2 결정. `check`, `RegressionJudge`, `check_result` 저장, 일괄 점검.
- **확인**: 정상 상태에서 전부 `OK`. `drop-index.sql` 실행 후 점검하면 해당 쿼리가 `FAIL`(이유: 접근 유형 악화, 시간 N배). 시간만 1.5~3배 느린 인위 케이스는 `WARN`. `restore-index.sql` 후 다시 `OK`.

### M3. 대시보드 요약 + 전후 비교 (데모 1·2단계) (약 3~4일)
- `/dashboard/summary`, `/comparison`, 프론트 대시보드·쿼리 상세 전후 비교 화면.
- **확인**: 브라우저에서 인덱스를 지우고 "다시 점검"을 누르면 요약에 실패 1건(빨강), 쿼리를 누르면 계획·시간·조회 행 수의 전후가 나란히 보인다. **여기까지가 LLM 없이도 의미 있는 중간 데모.**

### M4. 로컬 LLM 수정안 (데모 3단계) (약 4~5일)
- D3 결정. 프롬프트 입력(쿼리, `SHOW CREATE TABLE`, 기존 인덱스, 테이블 행 수, 현재 EXPLAIN, baseline EXPLAIN), JSON 구조화 응답, 스키마 검증(1회 재시도), `SuggestionGuard`, `suggestion` 저장, 상세 화면에 수정안 카드.
- **확인**: 실패 쿼리 상세에서 "수정안 생성"을 누르면 수십 초 안에 "`CREATE INDEX ...`" + 이유 + EXPLAIN 인용 근거 + 예상 개선 폭 카드가 나온다. 위험한 DDL을 억지로 주입한 목 응답은 카드에 "차단됨(사유)"으로 표시된다. Redis 제안은 "검증 불가, 설명만"으로 표시된다.

### M5. 샌드박스 실측 검증 (데모 4단계) (약 4~5일)
- 임시 스키마 복제 → baseline 상태(수정 전) 재측정 → 수정안 적용 → 재측정 → 재작성이면 결과 동등성 비교 → 정리. 작업 상태 폴링, 결과 카드.
- **확인**: 수정안 카드의 "샌드박스에서 검증"을 누르면 전/후 시간·행 수·계획과 실측 개선 %(예: 1200ms → 3ms)가 나타나고, 검증이 끝나면 `sandbox_*` 스키마가 남지 않는다. 개선이 없는 수정안은 `NO_IMPROVEMENT`로 솔직히 표시된다. 대상 `sample` 스키마의 인덱스는 변하지 않았음을 확인할 수 있다.

### M6. 통합 데모·마무리 (약 3~4일)
- 전체 데모 시나리오 스크립트(`docs/demo.md`: 복구 → 기준 측정 → 인덱스 삭제 → 점검 → 수정안 → 검증), `/dataset/export`, 에러·빈 상태·로딩 UI 다듬기, README 갱신, 수정안 품질 평가 세트 결과 기록.
- **확인**: README 순서만 따라 처음부터 끝까지(1차 완성 기준 1~4번) 막힘 없이 재현된다. `/dataset/export`에서 쿼리·계획·수정안·실측 개선 폭이 한 줄 JSON으로 나온다.

## 2인 분담 (겹치지 않는 작업 단위)

원칙: **패키지/폴더 단위로 소유**하고, 엔티티·API 계약(M0)은 둘이 같이 확정한 뒤 각자 소유 영역만 수정한다. 계약 변경은 PR로 상대 승인 후 반영.

- **A 담당 – 측정 파이프라인 (DB 쪽)**: `sample-app/`, `common`(DataSource), `query`, `measure`, `judge`, `sandbox`, Flyway 스키마 소유.
- **B 담당 – LLM·화면**: `advisor`, `dashboard`, `dataset`, `frontend/`, Ollama compose/모델 점검.

| 단계 | A | B | 동시 진행 가능? |
|---|---|---|---|
| M0 | DataSource·Flyway·샘플 시드·health 일부 | 프론트 뼈대(목 모드)·API 계약 초안·Ollama/모델 점검 | 가능 (계약 초안은 둘이 리뷰) |
| M1 | 등록 API·QueryMeasurer·baseline | 쿼리 관리 화면(목→실 API 전환) | 가능 |
| M2 | judge·check API | 대시보드 목 화면 + `dashboard` 읽기 서비스 골격 | 가능 |
| M3 | 비교 데이터 정확성(계획 요약 포맷) | 대시보드·상세 비교 화면 | 가능, A의 `check_result` 필요 |
| M4 | (여유) 안전장치 규칙 목록·`SuggestionGuard` 리뷰, 평가 세트용 케이스 SQL 준비 | `advisor` 전체·수정안 카드 | 가능 (B 주도, A는 입력 데이터 제공) |
| M5 | `sandbox` 전체 | 검증 결과 카드·폴링 UI | 가능 (`suggestion` 계약만 공유) |
| M6 | 데모 스크립트·시드 보강 | dataset export·UI 다듬기 | 가능 |

M4의 `SuggestionGuard`는 `advisor`(B)와 `sandbox`(A) 양쪽이 쓰므로 **A가 `guard` 로직을 소유**하고 B는 호출만 한다(단일 지점 보장).

## 위험 요소와 대응

1. **LLM 답변 품질(환각·잘못된 인덱스·형식 깨짐)**
   - 프롬프트에 스키마·기존 인덱스·EXPLAIN·행 수를 모두 넣어 근거 기반으로 제한한다. 응답은 JSON 구조화 출력 + 서버 측 스키마 검증, 실패 시 1회 재시도 후 `FAILED`로 기록한다.
   - 최종 판단은 LLM이 아니라 **샌드박스 실측**이다. 개선이 없으면 `NO_IMPROVEMENT`로 숨기지 않고 표시한다.
   - M4 시작 시 정답이 알려진 케이스 8~10개(인덱스 누락, 복합 인덱스 순서, 함수 사용으로 인덱스 무효화 등) 평가 세트를 만들어 모델별 통과율을 `docs/`에 기록한다. 테스트에서는 LLM을 가짜 클라이언트로 대체한다.
   - 모델·프롬프트 버전을 `suggestion`에 저장해 이후 비교·학습에 쓴다.
2. **샌드박스 격리**
   - 대상 DB 접속 계정은 `SELECT`(와 `EXPLAIN`) 전용, 샌드박스 계정은 임시 스키마(`sandbox_%`)에만 DDL 권한을 부여한다. 도구 DB 계정과 서로 접근 불가. 검증마다 새 임시 스키마, 완료·실패 모두 `finally`에서 `DROP`. 시작 시 남은 `sandbox_*`를 정리한다.
   - 복제 대상 테이블과 행 수 상한을 두고 초과 시 `SKIPPED`(사유 표시). 동시에 하나만 실행.
   - 세션별 `max_execution_time`으로 폭주 쿼리를 차단한다.
3. **수정안이 위험한 DDL일 때(`SuggestionGuard`, 적용 전 항상 통과해야 함)**
   - 실행 가능한 문장은 **허용 목록**만: `CREATE [UNIQUE] INDEX …`, `ALTER TABLE <t> ADD [UNIQUE] INDEX …`, 재작성은 단일 `SELECT`. 그 외(`DROP`, `TRUNCATE`, `DELETE`, `UPDATE`, `INSERT`, `GRANT`, `;`로 이어진 다중 문장, 주석 속 문장, `INTO OUTFILE`/`LOAD_FILE` 등) 전부 거부.
   - 대상 테이블은 해당 쿼리가 참조하는 테이블로 제한한다. 거부 사유는 `guard_reason`에 남기고 화면에 표시한다.
   - 적용은 사람이 "검증" 버튼을 눌렀을 때만, **샌드박스에만**. 대상 DB·운영 DB에 적용하는 코드 경로 자체를 만들지 않는다(자동 적용 금지 원칙).
   - 쿼리 재작성은 샌드박스에서 원본과 결과 동등성(행 수 + 정렬된 체크섬)을 비교해 다르면 `FAILED`.
4. **측정 노이즈**: 워밍업 + N회 중앙값, 캐시 영향 최소화(동일 조건 비교), 임계값에 최소 시간 가드를 둔다.
5. **샘플 데이터 규모**: 너무 작으면 인덱스 삭제 효과가 안 보이고 너무 크면 복제가 느리다. M0에서 20~50만 행 규모로 시작해 조정한다.
6. **Spring Boot 4 / 신규 의존성 호환**: Flyway·Testcontainers는 M0에서 먼저 붙여 빌드가 되는지 확인한다.

## 단계별 테스트 방법

공통: JUnit5 + **Testcontainers MySQL 8.4**로 통합 테스트(대상/샌드박스 DB 둘 다 컨테이너). 프론트는 Vitest + React Testing Library. 서비스 커버리지 목표 80%.

- **M0**: 컨텍스트 로드 테스트, Flyway 마이그레이션 적용 테스트, health 엔드포인트 테스트. 수동: `docker compose up`, 시드 행 수 조회.
- **M1**: `ExplainParser` 단위 테스트(저장된 EXPLAIN JSON 샘플), SQL 검증기 테스트(`SELECT` 외 거부), 측정기 통합 테스트(Testcontainers에서 실제 EXPLAIN). 수동: 시드 쿼리 baseline 값 확인.
- **M2**: `RegressionJudge` 표 기반 단위 테스트(경계값: 1.49/1.5/2.99/3배, 5ms 미만, 계획 악화). 통합 테스트: 인덱스 drop → `FAIL`, 복구 → `OK`. 수동: 샘플 스크립트로 재현.
- **M3**: API 컨트롤러 테스트(MockMvc), 프론트 컴포넌트 테스트(상태 배지, 비교 표), 수동 E2E(브라우저에서 인덱스 삭제 → 점검 → 실패 표시).
- **M4**: `SuggestionParser`/`SuggestionGuard` 단위 테스트(위험 DDL 목록 전부 거부, 허용 목록 통과, 다중 문장·주석 우회), `OllamaClient`는 WireMock/MockWebServer로 정상·타임아웃·깨진 JSON, 평가 세트로 모델 실사용 점검 1회(수동, 결과 문서화).
- **M5**: `SuggestionVerifier` 통합 테스트(인덱스 수정안 적용 시 개선, 개선 없는 수정안 `NO_IMPROVEMENT`, 가드 거부 시 미실행, 실패 시 임시 스키마 정리, 대상 스키마 무변경 단언, 재작성 결과 불일치 `FAILED`).
- **M6**: 전체 시나리오 E2E 1건(Playwright 또는 스크립트: 복구→baseline→인덱스 삭제→점검→수정안(가짜 LLM)→검증), 실제 Ollama로 수동 데모 1회, `/dataset/export` 스키마 검증.

## 핵심 파일 (신규 생성 위주)

- `backend/build.gradle` — Flyway, Testcontainers 추가
- `backend/src/main/resources/application.properties`, `db/migration/V1__init.sql`
- `backend/src/main/java/com/querysentinel/{common,query,measure,judge,advisor,sandbox,dashboard,dataset}/`
- `docker/docker-compose.yml` — 샌드박스 계정 권한 초기화 스크립트 추가(D4)
- `sample-app/` — `schema.sql`, `seed.sql`, `queries.json`, `drop-index.sql`, `restore-index.sql`
- `frontend/src/` — 라우팅, API 클라이언트, 대시보드/상세/관리 화면
- `docs/api-contract.md`, `docs/demo.md`

재사용할 기존 자산: `docker/docker-compose.yml`(도구/샌드박스 DB, Ollama profile), `.env.example`, `backend` 의존성(JPA, validation, actuator, webmvc, MySQL 드라이버), `frontend` Vite 템플릿.

## 검증 (이 계획의 완료 기준)

M6 데모 스크립트를 처음부터 실행해 1차 완성 기준 4개 항목이 모두 동작하고, 단계별 테스트가 통과하며, `sample` 스키마가 검증 후에도 변하지 않았음을 확인한다.
