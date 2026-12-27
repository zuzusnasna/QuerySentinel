<div align="center">

# 🔎 QuerySentinel

**느린 쿼리를 찾고, 고치는 방법을 격리 DB에서 실측해 보여주는 자체 호스팅 도구**

![Java](https://img.shields.io/badge/Java-21-orange) ![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0-6DB33F) ![React](https://img.shields.io/badge/React-19-61DAFB) ![MySQL](https://img.shields.io/badge/MySQL-8.4-4479A1) ![PostgreSQL](https://img.shields.io/badge/PostgreSQL-supported-4169E1)

<img src="images/login.jpg" alt="QuerySentinel 로그인 화면: 터미널 창 안의 부엉이와 아이디, 비밀번호 입력칸" width="720">

[빠른 시작](#7-전체-실행-순서) · [화면](#화면) · [진단](#진단) · [CI에서 점검하기](#ci에서-점검하기) · [운영](operations.md)

</div>

프로젝트나 DB를 넣으면 **조회와 인덱스의 성능 문제를 찾고, 고치는 방법까지 검증해서 보여줍니다.** 등록한 쿼리는 정해진 시각마다 다시 재서 변경 뒤의 성능 회귀를 잡습니다.

| | 하는 일 |
|---|---|
| 🩺 **진단** | 프로젝트 파일이나 연결한 DB에서 느려질 쿼리와 인덱스 문제를 찾습니다 |
| 🛠 **수정안** | LLM 없이 규칙만으로 인덱스·재작성안을 만듭니다(로컬 LLM은 선택) |
| 🧪 **실측 검증** | 샌드박스에 적용해 시간·읽은 행·결과 동일성을 확인합니다 |
| 🚦 **CI 게이트** | 성능이 나빠지면 빌드를 실패시킵니다 |

상시 모니터링 도구(APM)를 대신하지는 않습니다. 아래를 알려주는 것이 목표입니다.

- **왜** 느려졌는지 (실행 계획 전후 비교)
- **무엇으로** 고칠지 (실행 가능한 DDL/쿼리 수정안. `EXPLAIN` 기반 규칙이 만들고, 켜 두면 규칙이 못 고친 쿼리는 로컬 LLM에 물음)
- 고치면 **실제로 얼마나** 빨라지는지 (샌드박스 DB에 적용해 재측정한 실측값)

> 의도와 범위의 상세 내용은 [docs/intent/query-regression-platform.md](intent/query-regression-platform.md)를 봅니다.

## 동작 흐름

```text
1. 감시할 쿼리 등록 (샘플 앱 쿼리)
        ↓
2. 기준(baseline) 측정: EXPLAIN / 실행 시간 / 조회 행 수 저장
        ↓
3. 변경 후 재측정 → 기준과 비교 → 정상 / 경고 / 실패 판정
        ↓
4. 대시보드 첫 화면: 전체 쿼리 상태 요약 → 느려진 쿼리를 눌러 전후 비교
        ↓
5. 규칙 엔진이 근거(EXPLAIN)와 함께 구체적인 수정안 생성
        ↓
6. 수정안을 샌드박스 DB에 적용 → 재측정 → 실측 개선 폭 표시
```

수정안은 자동으로 적용하지 않고, 근거와 함께 사람에게 보여줍니다.

- 인덱스 추가, 쿼리 재작성: 샌드박스에서 실측 검증합니다.
- 시간이 10% 이상 줄고 전후 측정 범위가 겹치지 않거나, 50% 이상 줄었거나, 조회 행이 10% 이상 줄었을 때만 개선으로 봅니다. MySQL은 파생 테이블(`FROM` 절 서브쿼리, CTE)을 만들며 읽은 행을 세지 않으므로, 그런 쿼리는 점검·검증·시험 모두 시간과 실행 계획으로만 판단합니다.
- 재작성은 원래 쿼리와 같은 행을 돌려주는지도 비교하고, 다르면 실패로 표시합니다(행 순서는 비교하지 않음).
- Redis 캐싱: 인덱스나 재작성으로 읽는 행을 줄일 수 없을 때만 제안합니다. `EXPLAIN` 재측정으로 효과를 검증할 수 없으므로, 1차에서는 근거 기반 설명으로만 제시합니다.

## 화면

| 화면 | 볼 수 있는 것 |
|---|---|
| 대시보드 `/` | 점검할 때마다의 전체 상태, 우선 처리할 문제 최대 3가지(느려진 쿼리와 최근 진단의 심각한 문제), 적용한 수정안의 전후 시간, 쿼리별 최근 점검 30회 |
| 진단 `/diagnose` | 프로젝트 파일이나 연결된 DB를 분석. 목록에서 문제를 고르면 읽은 행과 돌려준 행, 쿼리에서 문제가 된 부분, 고치는 방법이 나오고, DB 진단이면 그 자리에서 샌드박스로 실측 |
| 쿼리 상세 `/queries/{id}` | 전후 비교와 실행 계획 해설, 파라미터별 결과, 점검 추이(최근 30회), 수정안과 샌드박스 검증, Markdown 리포트 복사 |
| 쿼리 관리 `/queries` | 쿼리 등록과 삭제. 파라미터를 최대 5세트까지 적으면 모두 재고 가장 나쁜 결과로 판정 |
| 느린 쿼리 가져오기 `/queries/import` | 슬로우 쿼리 로그를 올려 시간을 많이 쓴 쿼리를 골라 등록 |
| 인덱스 점검 `/indexes` | 테이블별 인덱스와 그것을 쓰는 감시 쿼리, 중복 인덱스를 숨기기 → 확인 → 삭제 순서로 정리하는 DDL(도구가 실행하지 않음), DB 사용 통계로 찾은 미사용·통합 후보(연결한 서버 한 대의 통계라 복제본과 통계를 모은 기간을 따로 확인해야 함). 통합 후보는 샌드박스에서 실측해 느려지는지 표시(감시 쿼리만 잼) |
| 계정 `/users`, 작업 기록 `/audit` | 관리 권한만. 자기 팀의 계정과 권한, 누가 언제 무엇을 했는지 |
| 팀 `/teams` | 운영 권한만. 팀을 만들고 팀마다 감시할 DB와 알림을 연결 |
| 미리 시험하기 `/simulate` | 스키마를 바꾸거나 데이터가 2~10배로 늘면 감시 쿼리가 어떻게 되는지 샌드박스에서 실측 |

화면은 터미널 모양이고, 픽셀 부엉이의 색과 표정이 쿼리 상태를 따라 바뀝니다. 상태는 글자로도 함께 적습니다. 테마는 라이트(흰 바탕), 다크(검은 바탕), 초록 가운데 고를 수 있고, 고르기 전에는 기기 설정에 따라 라이트나 다크를 씁니다.

고른 테마는 그 브라우저에 저장됩니다.

인덱스 수정안을 검증할 때는 다른 감시 쿼리에 주는 영향, 인덱스 크기, 1,000행을 넣는 시간(커밋 제외)도 함께 잽니다. 결과에는 예상 행 수와 실측의 차이, 측정이 흔들린 범위, 적용 전 주의점, 되돌리는 DDL이 붙습니다.

데이터 증가 시험은 기존 행을 복사하고 정수 기본 키만 새로 붙입니다. 값의 종류는 늘지 않으므로 실제 증가 양상과 다를 수 있고, 다른 유니크 인덱스가 있는 테이블은 늘리지 못합니다(결과에 표시).

## 진단

쿼리를 하나씩 등록하지 않고 전체를 한 번에 봅니다. 찾은 쿼리를 실행하지 않고, 대상 DB도 바꾸지 않습니다.

- **연결된 DB**: 팀에 연결된 DB의 스키마와 감시 쿼리, 실행 통계(MySQL은 `performance_schema`, PostgreSQL은 `pg_stat_statements`)를 읽어, 심각·주의 문제를 먼저, 참고를 뒤에 두고 각각 실행 시간에 심각도 가중치를 곱한 순서로 보여줍니다. 행 수와 실행 통계를 모르는 프로젝트 파일 진단에서는 날짜·시각 컬럼이 있는(행이 계속 쌓이는) 테이블만 "심각"으로 두고 나머지는 "주의"로 낮춥니다. 통계를 읽으려면 [우리 DB에 연결하기](#우리-db에-연결하기)의 `events_statements_summary_by_digest` 권한이 필요하고, 없으면 스키마와 감시 쿼리만 봅니다.
- **프로젝트**: MySQL과 PostgreSQL 중 무엇을 쓰는지는 DDL과 설정을 보고 스스로 가립니다. 폴더를 압축한 `.zip`이나 `.sql` 파일(최대 50MB)을 올립니다. JPA 엔티티와 리포지토리, MyBatis XML, Java·Kotlin·Python·JavaScript·TypeScript·PHP·Go·Ruby·C# 코드 안의 SQL, DDL을 읽습니다. 올린 파일은 저장하지 않지만, 결과에 담긴 쿼리는 코드에 적힌 값 그대로 남습니다. DB를 연결하지 않아도 담당자가 DB에서 직접 뽑은 파일을 zip에 함께 넣을 수 있습니다. `rowcounts.csv`(테이블, 행 수)는 작은 테이블의 심각도를 낮추고, `querystats.csv`(`query,calls,total_ms`)는 오래 걸리는 문제를 위로 올립니다. 테이블 안의 데이터는 들어가지 않으며, 뽑는 명령은 진단 화면에 있습니다.
- 찾는 문제: 조건·정렬에 맞는 인덱스 없음, 컬럼 가공, 형변환, 앞쪽 `%` 검색, 인덱스 없는 OR, 뒤쪽 페이지, 행마다 도는 서브쿼리, 반복문 안의 쿼리(N+1), 중복되거나 너무 많은 인덱스, 기본 키 없음.
- 실행하지 않고 내린 추정입니다. 적용하기 전에 미리 시험하기로 재 보세요. 문자열을 이어 붙여 만드는 SQL은 해석하지 못해 건수만 보이고, MyBatis의 동적 조건은 모두 쓰인다고 봅니다.
- 결과는 팀마다 최근 20건을 보관합니다.

## 느린 쿼리 가져오기

감시할 쿼리를 하나씩 입력하는 대신 MySQL이나 MariaDB의 슬로우 쿼리 로그 파일(최대 50MB)을 올립니다. 운영 DB에는 연결하지 않습니다. PostgreSQL 로그는 아직 읽지 못하므로 진단 화면을 씁니다.

- 값만 다른 쿼리를 하나로 묶어, 시간을 모두 합쳐 많이 쓴 순서로 50개까지 보여줍니다. 골라서 등록합니다.
- 로그 파일은 저장하지 않습니다. 날짜와 날짜 형식을 뺀 문자열, 8자리 이상의 숫자는 개인정보일 수 있어 서버가 가리고 보냅니다. 가린 값은 등록할 때 직접 채우며, 고객의 실제 값 대신 스테이징 DB에 있는 시험용 값을 씁니다.
- SELECT가 아닌 문장, 힌트 주석이나 16진수 값이 있는 쿼리, `스키마.테이블`로 쓴 쿼리는 가져오지 못하고 건수만 보여줍니다.

로그는 운영 DB 관리자가 `SET GLOBAL slow_query_log = 1`로 켜고 `SHOW VARIABLES LIKE 'slow_query_log_file'`의 파일에서 받습니다. 얼마나 느린 쿼리부터 남길지는 `long_query_time`(초)으로 정합니다.

## 규칙이 고치는 쿼리

규칙은 LLM 없이 바로 답합니다. 인덱스 추가·복구, 깊은 `OFFSET`, 반복되는 집계 서브쿼리, `OR` 나누기에 더해 아래 모양을 결과가 같은 쿼리로 바꿉니다.

| 갈래 | 바꾸는 모양의 예 |
|---|---|
| 날짜 | `YEAR(c) = 2026 AND MONTH(c) = 3`, `DATE_FORMAT(c, '%Y-%m') = ...`, `date_trunc('month', c) = ...`, `to_char(c, ...)`, `DATEDIFF(NOW(), c) <= 7`, `c LIKE '2026-03%'`, `FROM_UNIXTIME(c)`, `CONVERT_TZ(c, ...)` |
| 숫자 | `c * 3 > 31`, `c / 10 = 3`, `ABS(c - 100) <= 5`, `FLOOR(c)`, `CAST(c AS CHAR) = '1'`, `LPAD(c, 8, '0')`, `INET_NTOA(c)` |
| 글자 | `LEFT(c, 2) = 'AB'`, `LOCATE('AB', c) = 1`, 대소문자를 가리지 않는 컬럼의 `LOWER(c)`, `CONCAT('ORD-', c)`, `FIND_IN_SET(c, ...)`, `HEX(c)`, `uuid::text` |
| NULL과 조건식 | `COALESCE(c, 0) = 0`, `NULLIF(c, '')`, `IF(...) = 1`, `CASE ... END = 1`, `IS NOT DISTINCT FROM`, `REGEXP '^AB'`, `(a, b) > (1, 2)`, `(SELECT COUNT(*) ...) > 0` |
| 구조 | 묶는 컬럼에 건 `HAVING`, 기본 키가 있는 `DISTINCT`, 쓰지 않는 `LEFT JOIN`, `UNION ALL` 바깥의 `LIMIT`, PostgreSQL의 `MATERIALIZED`와 `OFFSET 0` |

`WHERE`와 `ON`에서 `AND`, `OR`로 이어진 조건만 바꿉니다. `NOT` 안이나, `TRIM(c)`처럼 바꾸면 고르는 행이 달라질 수 있는 모양은 그대로 둡니다. 모양마다 MySQL 8.4와 PostgreSQL 16에서 바꾸기 전후에 고른 행이 같은지 시험합니다(`RewriteRuleEquivalenceTests`). 새 모양은 `backend/src/test/resources/rewrite-rules-*.txt`에 한 줄씩 더합니다.

## 로컬 LLM에 묻기 (선택)

규칙이 수정안을 찾지 못했거나 캐싱만 권할 때, 규칙의 수정안이 샌드박스에서 모두 효과가 없었을 때 로컬 Ollama에 한 번 더 묻습니다. 기본은 꺼져 있습니다. 모델을 받은 뒤, 쿼리 화면의 수정안 구역이나 **팀** 화면에서 스위치로 켜고 끕니다. 서버 전체에 적용되고 다시 켤 필요가 없으며, 운영 권한이 있어야 바꿀 수 있습니다. 끄면 기다리던 요청은 묻지 않고 끝내고, 이미 물은 답만 마저 받습니다.

```powershell
ollama pull qwen2.5-coder:7b
```

- **수정안 만들기**를 누르면 규칙의 결과를 먼저 보여주고, LLM의 답은 뒤에서 기다립니다. CPU에서는 몇 분 걸릴 수 있고 한 번에 하나씩 묻습니다.
- 답은 규칙의 수정안과 똑같이 `SuggestionGuard`를 거치고, 통과하면 바로 샌드박스에서 전후를 잽니다. 개선을 확인하지 못한 답은 권하지 않습니다.
- 답이 효과가 없거나 거부되면 그 이유와 잰 값을 알려 주며 세 번까지 묻습니다.
- 재작성은 지금 데이터의 결과뿐 아니라, 조건의 경계값과 NULL로 채운 작은 테이블에서도 원래 쿼리와 같은지 비교합니다(PostgreSQL도 같음). 모든 경우를 증명하는 것은 아니니 적용하기 전에 확인하세요.
- 쿼리(파라미터 값 포함), 테이블·컬럼·인덱스 이름, 행 수, 실행 계획을 보냅니다. 조회한 데이터는 보내지 않습니다. 주소가 이 PC나 사설망이 아니거나 Ollama 클라우드 모델이면 보내기 전에 멈춥니다.
- 추론하는 동안 CPU를 많이 씁니다. 감시 대상 DB와 같은 PC에서 돌리면 그동안 잰 시간이 길게 나올 수 있습니다.

| 환경변수 | 기본값 | |
|---|---|---|
| `QS_LLM_ENABLED` | `false` | 화면에서 한 번도 바꾸지 않았을 때의 값 |
| `QS_LLM_URL` | `http://localhost:11434` | Ollama 주소. `--profile app`에서는 `http://ollama:11434` |
| `QS_LLM_MODEL` | `qwen2.5-coder:7b` | 모델 |
| `QS_LLM_TIMEOUT_SECONDS` | `600` | 답을 기다리는 시간 |

## 수정안을 적용한 뒤

도구는 수정안을 대상 DB에 적용하지 않습니다. 직접 적용한 뒤 적용했다고 표시하면 대상 DB에서 다시 재서, 수정안을 만들 때의 값과 비교한 실제 효과를 남깁니다. 인덱스가 대상 DB에 없으면 기록하지 않습니다. 쿼리 재작성은 바꾼 SQL을 재며, 감시 중인 쿼리는 그대로이므로 바꾼 SQL을 새로 등록합니다.

## 1차 완성 기준

샘플 DB에서 인덱스를 지우면 아래가 끝까지 동작하는 데모입니다.

1. 대시보드 요약에 '실패'로 표시된다.
2. 쿼리를 누르면 실행 계획, 시간, 조회 행 수의 전후 비교가 보인다.
3. 로컬 LLM이 실행 가능한 수정안과 근거를 낸다.
4. 샌드박스에서 적용·재측정한 실측 결과가 함께 표시된다.

5. 합성 데이터셋과 평가 세트로 기본 모델과 파인튜닝 모델을 비교한 결과가 문서로 남는다. (학습은 RunPod GPU 사용 가능, 외부에는 합성 데이터만 올림)

1차에서 하지 않는 것: GitHub PR 연동, 운영 DB 직접 연결과 상시 감시, MySQL과 PostgreSQL 외 DB, 수정안 자동 적용, 실제 기업 데이터로 하는 학습, 재학습 자동화.

## Tech Stack

- Backend: Spring Boot 4.0.10, Java 21, Gradle
- Frontend: React 19, Vite
- Database: MySQL 8.4 (도구 DB와 샌드박스 DB를 분리)
- ORM: Spring Data JPA / Hibernate, 스키마 관리: Flyway
- Local LLM: Ollama (선택, 기본은 꺼짐. 평가와 학습 데이터는 `ml/`)
- Container: Docker Compose

## Project Structure

```text
QuerySentinel/
├── backend/                 # Spring Boot (측정·판정·수정안·샌드박스 검증 API)
├── frontend/                # React + Vite (대시보드)
├── sample-app/              # 감시 대상 샘플 스키마·데이터·쿼리, 인덱스 삭제/복구 스크립트
├── docker/
│   ├── Dockerfile           # 화면과 API를 담은 배포 이미지
│   ├── docker-compose.yml   # 도구 MySQL, 앱(--profile app), 샘플 MySQL(--profile sample), Ollama(--profile llm)
│   └── sandbox-init/        # 대상·샌드박스 계정 권한과 샘플 데이터 초기화
├── docs/
│   └── intent/              # 확정된 의도와 범위
├── .env.example             # 환경변수 예시
└── .gitignore
```

## 아키텍처

```text
 frontend ──(REST)──▶ backend ──▶ 도구 MySQL (:3308)            쿼리·측정·판정·수정안·검증 이력
                         │
                         ├─qs_target──▶ 연결한 DB의 스키마          감시 대상 (읽기 전용)
                         │
                         └─qs_sandbox─▶ 같은 DB의 sandbox_*        검증마다 만들고 지우는 임시 스키마
```

- 처음에는 연결된 DB가 없습니다. **팀** 화면에서 연결하며, 데모용 샘플 DB는 따로 띄웁니다.
- `qs_target`은 감시할 스키마를 읽기만 합니다. `qs_sandbox`는 그 스키마를 읽고 `sandbox_*`에만 쓸 수 있습니다. **팀** 화면은 저장할 때 이보다 많은 권한(MySQL의 `sandbox_*` 밖 쓰기·관리 권한, PostgreSQL의 superuser 같은 관리 역할이나 테이블 쓰기 권한)이 있는 계정을 거부합니다. 환경변수로 정한 기본 팀의 계정도 처음 쓸 때 같은 검사를 해 과하면 거부합니다. 검사를 통과한 뒤에 늘린 권한은 다시 보지 않으므로, 계정은 아래 "우리 DB에 연결하기"대로 만드세요. 보안 점검 결과와 남은 위험은 [security.md](security.md)에 있습니다.
- 수정안은 실행 직전에 허용 목록 검사(`SuggestionGuard`)를 거칩니다. 원래 쿼리에 있는 테이블에 인덱스를 추가하는 문장 하나와 단일 `SELECT`만 통과합니다.
- `/api`는 로그인해야 쓸 수 있고, 상태를 바꾸는 요청에는 CSRF 토큰이 필요합니다. 비밀번호를 1분에 한 주소에서 한 계정에 10번, 한 주소에서 50번, 한 계정에 100번 틀리면 잠시 로그인을 막습니다. 기본은 `127.0.0.1`에서만 접속을 받습니다.
- 데이터는 팀별로 나뉘고, 서버가 요청에 적힌 값이 아니라 로그인 정보의 팀으로 찾습니다. 다른 팀의 번호를 넣으면 없는 것으로 답합니다. 번호를 받는 모든 주소가 이렇게 답하는지 `TeamIsolationTests`가 확인하므로, 주소를 추가하면 이 테스트도 통과해야 합니다.
- 권한은 보기, 작업, 관리, 운영 네 가지이고 서버가 요청마다 확인합니다. 권한이나 팀, 비밀번호를 바꾸거나 계정을 중지하면 남아 있던 로그인도 바로 끊깁니다.
- 로그인과 상태를 바꾸는 요청은 거부된 것까지 `audit_log`에 남습니다. 비밀번호와 쿼리 파라미터는 남기지 않지만, 시험한 DDL은 남습니다.
- SSO 계정은 이메일이 아니라 발급자(`iss`)와 고유 번호(`sub`)로 찾습니다. 이름이 같은 비밀번호 계정과 합치지 않으며, SSO 토큰은 저장하지 않습니다.
- 로그인, 측정 순서, 로그인 실패 횟수, 정기 점검 상태는 도구 DB에 있어 서버 여러 대가 함께 씁니다.
- 샌드박스 작업은 DB 서버마다 한 번에 하나씩 돌고, 끝나면 임시 스키마를 지웁니다. 스키마 변경 시험도 허용 목록(`SchemaChange`)을 통과한 문장만 실행하며, 한 번에 같은 테이블의 3문장까지입니다.

판정 기준과 측정 횟수는 `backend/src/main/resources/application.properties`의 `querysentinel.*`에서 바꿉니다.

| 판정 | 기본 조건 (기준 측정 대비) |
|---|---|
| 실패 | 시간 또는 조회 행 수가 3배 이상, 접근 유형이 전체 스캔(`ALL`)으로 악화, 쿼리 실행 실패 |
| 경고 | 시간 또는 조회 행 수가 1.5배 이상 |

기준 시간이 5ms 미만이면 시간은 보지 않고, 현재 조회 행 수가 100행 미만이면 행 수는 보지 않습니다. 실행 계획과 행 수가 그대로인데 시간만 느려졌으면 한 번 더 재서 빠른 쪽으로 판정합니다. 그래도 경고 수준이면, 이번에 가장 빨랐던 실행이 기준에서 가장 느렸던 실행보다 느리지 않을 때 측정 오차로 봅니다. 점검이 5번 이상 쌓이면 그 쿼리의 평소 시간 오차 안에서는 경고하지 않습니다.

쿼리마다 경고와 실패 시간(ms)을 직접 정할 수도 있습니다. 하나라도 정하면 그 쿼리의 시간은 배율 대신 이 값으로 판정하고, 조회 행 수와 전체 스캔 판정은 그대로입니다. 다음 점검부터 적용됩니다.

확인한 경고나 실패는 알림을 1~30일 동안 끌 수 있습니다. 화면의 판정은 그대로이고, 더 나빠지면 끈 동안에도 알립니다. 정기 점검에서 정상으로 돌아오면 풀립니다. 알림 주소가 맞는지는 시험 알림으로 확인합니다.

## 바로 쓰기

Docker Desktop만 있으면 됩니다. 프로젝트 루트의 `start.cmd`를 더블클릭하면 `.env`를 만들고(있으면 그대로 둠), 화면과 API를 컨테이너로 빌드해 띄운 뒤 `http://localhost:8080`을 엽니다. 코드를 받은 뒤 다시 실행하면 새 코드로 다시 빌드합니다. 끌 때는 창에 표시되는 `docker compose ... down` 명령을 씁니다.

Windows가 아니면 `.env.example`을 `.env`로 복사해 값을 채운 뒤 "8. 서비스로 띄우기"의 명령을 씁니다.

컨테이너로 띄운 앱에서 이 PC의 DB를 연결할 때는 주소에 `localhost` 대신 `host.docker.internal`을 씁니다.

아래 1~7은 코드를 고치는 개발용 실행 방법입니다.

## 1. Prerequisites

- Java 21
- IntelliJ IDEA
- Node.js / npm
- Docker Desktop
- Git

## 2. Clone

```bash
git clone https://github.com/zuzusnasna/QuerySentinel.git
cd QuerySentinel
```

## 3. 환경변수 설정

실제 비밀번호가 포함된 `.env`는 Git에 올리지 않습니다. 프로젝트 루트에서 `.env.example`을 복사해 `.env`를 만듭니다. `start.cmd`나 `node start.mjs`로 시작하면 `.env`가 없을 때 비밀번호와 `QS_SECRET_KEY`를 난수로 채워 만들어 주므로 이 단계는 건너뜁니다. 이미 있는 `.env`는 바꾸지 않고, DB 볼륨이 남아 있으면 그 DB의 비밀번호는 예시 값을 넣습니다.

```powershell
Copy-Item .env.example .env
```

`.env`를 열고 비밀번호를 본인이 쓸 값으로 바꾸고, **팀** 화면에서 DB를 연결하려면 `QS_SECRET_KEY`의 주석을 풀고 값을 넣습니다.

| 변수 | 용도 |
|---|---|
| `QS_PASSWORD` | 처음 띄울 때 만드는 `admin` 계정의 비밀번호(12자 이상). 그 뒤에는 화면에서 바꿈 |
| `MYSQL_ROOT_PASSWORD` | 도구 DB root 비밀번호 |
| `MYSQL_PASSWORD` | Spring Boot가 쓰는 `qs_app` 계정 비밀번호 |
| `SANDBOX_MYSQL_ROOT_PASSWORD` | 샘플 DB root 비밀번호 |
| `SANDBOX_MYSQL_PASSWORD` | 샘플 DB의 `qs_sandbox` 계정 비밀번호 |
| `TARGET_MYSQL_PASSWORD` | 샘플 DB를 읽는 `qs_target` 계정 비밀번호 |
| `QS_SECRET_KEY` | **팀** 화면에서 DB를 연결할 때 필요. 저장하는 비밀번호를 암호화하는 열쇠(32자 이상 임의 값) |

> MySQL 컨테이너를 처음 만들 때 `.env` 값으로 계정이 생성됩니다.
> 이미 볼륨이 생긴 뒤에 비밀번호만 바꾸면 기존 DB 계정 비밀번호는 바뀌지 않습니다.
> 바꾸려면 볼륨을 지우고 다시 만들어야 합니다 (`docker compose -f docker/docker-compose.yml --profile sample down -v`, 저장된 데이터가 모두 삭제됩니다).

## 4. DB 실행

프로젝트 루트에서 실행합니다.

```powershell
docker compose -f docker/docker-compose.yml up -d
```

도구 DB만 뜹니다. 감시할 DB는 로그인한 뒤 **팀** 화면에서 연결합니다("우리 DB에 연결하기" 참고).

샘플 DB로 먼저 써 보려면 `--profile sample`을 붙이고, `.env.example`의 `QS_TARGET_URL` 줄을 `.env`에 넣은 뒤 백엔드를 다시 켭니다. 이 값이 있으면 기본 팀은 화면이 아니라 이 주소의 DB를 씁니다.

```powershell
docker compose -f docker/docker-compose.yml --profile sample up -d
```

샘플 DB는 처음 뜰 때 데이터(주문 20만 건, 주문 항목 40만 건)를 넣습니다. 끝나기 전에는 접속되지 않으며, 진행 상황은 `docker logs querysentinel-sandbox-mysql`로 봅니다.

> 샘플 볼륨은 처음 만들 때만 초기화됩니다. `sandbox-init`이나 `sample-app/schema.sql`이 바뀌기 전에 만든 볼륨에는 새 계정·데이터·인덱스가 없습니다. 위의 `down -v`로 볼륨을 지우고 다시 만드세요.

로컬 LLM(Ollama)까지 함께 띄울 때는 `--profile llm`을 붙이고 모델을 받습니다. PC에 Ollama를 이미 설치했다면 필요 없습니다.

```powershell
docker compose -f docker/docker-compose.yml --profile llm up -d
```

```powershell
docker exec querysentinel-ollama ollama pull qwen2.5-coder:7b
```

상태 확인:

```powershell
docker compose -f docker/docker-compose.yml ps
```

| 항목 | 도구 DB | 샘플 DB(`--profile sample`) |
|---|---|---|
| Host | `localhost` | `localhost` |
| Port | `3308` | `3309` |
| Database | `querysentinel` | `sample` |
| User | `qs_app` | `qs_target`(읽기), `qs_sandbox`(검증) |
| Password | `.env`의 `MYSQL_PASSWORD` | `.env`의 `TARGET_MYSQL_PASSWORD`, `SANDBOX_MYSQL_PASSWORD` |

컨테이너 내부 포트는 둘 다 `3306`이고, 로컬 PC에서는 위 포트로 접근합니다.

## 5. Backend 실행

비밀번호는 루트의 `.env`에서 읽습니다. 같은 이름의 환경변수가 있으면 환경변수가 우선합니다.

- IntelliJ: `backend/src/main/java/com/querysentinel/BackendApplication.java`를 실행합니다.
- Gradle:

```powershell
cd backend
.\gradlew.bat bootRun
```

Backend 주소: `http://localhost:8081`

테스트는 Docker가 켜져 있어야 합니다. 실제 MySQL 8.4 컨테이너를 따로 띄워 돌리므로 위에서 띄운 DB는 건드리지 않습니다. SQL Server·Oracle 테스트(`MsSqlTests`, `OracleTests`)는 각 이미지를 받고 그 약관에 동의해 실행하므로, 환경 변수 `CI=true`인 CI에서는 건너뜁니다.

```powershell
.\gradlew.bat test
```

## 6. Frontend 실행

```powershell
cd frontend
npm install
npm run dev
```

Vite 개발 서버: `http://localhost:5173` (`/api` 요청은 백엔드로 전달)

테스트와 검사: `npm test`, `npm run lint`

화면 E2E: `npm run e2e`. Docker와 Chrome이 필요합니다. 임시 MySQL을 띄운 백엔드(8091)와 화면(5174)을 따로 켜므로 개발 서버와 겹치지 않습니다. 다른 브라우저는 `QS_E2E_CHANNEL=msedge`처럼 지정합니다.

GitHub에 푸시하면 백엔드 테스트와 프론트 검사·테스트·빌드가 자동으로 돕니다(`.github/workflows/test.yml`).

## 7. 전체 실행 순서

개발 서버를 한 번에 켜려면 프로젝트 루트에서 실행합니다. JDK 21과 Node.js가 필요합니다.

```powershell
node start.mjs
```

`.env`가 없으면 먼저 만듭니다(3번 참고). 로그인 비밀번호는 `.env`의 `QS_PASSWORD`입니다. Docker Desktop, DB, 백엔드, 프론트를 차례로 켜고 브라우저를 엽니다. 이미 켜진 것은 건너뛰므로, 백엔드를 IntelliJ에서 디버그로 먼저 켜 두고 실행해도 됩니다. `Ctrl+C`로 끄면 백엔드와 프론트가 꺼지고 DB 컨테이너는 남습니다.

하나씩 켤 때의 순서:

```text
1. Git clone
      ↓
2. .env.example → .env 복사 후 비밀번호와 QS_SECRET_KEY 설정
      ↓
3. Docker Desktop 실행
      ↓
4. docker compose up -d (필요하면 --profile sample, --profile llm)
      ↓
5. BackendApplication 실행
      ↓
6. frontend에서 npm install → npm run dev
```

### 데모: 인덱스가 사라진 회귀 잡기

"4. DB 실행"대로 샘플 DB를 연결하고 백엔드와 프론트를 켠 뒤, 프로젝트 루트에서 실행합니다.

```powershell
# 1. 샘플 쿼리 11개를 등록하고 기준을 측정
node --env-file=.env sample-app/register-queries.mjs

# 2. 누군가 인덱스를 지운 상황을 재현
docker exec querysentinel-sandbox-mysql sh /sample-app/apply.sh drop-index
```

3. `http://localhost:5173`에서 **전체 다시 점검** → "회원별 최근 주문"이 실패로 바뀝니다.
4. 쿼리를 눌러 전후 비교를 보고 **수정안 만들기** → **샌드박스에서 검증**을 누릅니다.

```powershell
# 5. 원래대로
docker exec querysentinel-sandbox-mysql sh /sample-app/apply.sh restore-index
```

나머지 샘플 쿼리는 회귀가 아니라 원래 느린 쿼리입니다. `DATE()` 함수, 형변환, 깊은 `OFFSET`, 전체 집계에 대한 재작성·인덱스·캐싱 수정안을 볼 수 있습니다.

**인덱스 점검** 화면에는 일부러 넣어 둔 중복 인덱스 `idx_order_items_order`가 나옵니다.

검증한 수정안은 `GET /api/dataset/export`에서 JSONL로 받습니다.

### CI에서 점검하기

**API 토큰** 화면(관리·운영 권한)에서 토큰을 발급하면, 로그인 없이 우리 팀의 전체 점검을 실행할 수 있습니다. 토큰은 발급할 때 한 번만 보이고 서버에는 해시만 남습니다. 점검 실행 말고는 아무것도 할 수 없고, 폐기하면 바로 막힙니다. 기본 90일 뒤 만료되며(최대 1년), 만료 없음은 직접 골라야 합니다. 발급한 계정이 중지되거나 그 팀의 관리 권한을 잃어도 막힙니다. 비밀번호를 재설정하면 그 계정이 발급한 토큰은 모두 폐기됩니다(본인이 바꾸는 것은 그대로). 한 주소에서 1분에 20번 틀리면 그 뒤의 틀린 토큰은 429로 돌려보냅니다. 쓸 수 있는 토큰은 막지 않습니다. 발급·폐기·사용은 작업 기록에 남습니다.

```powershell
$env:QS_URL = 'http://localhost:8081'; $env:QS_API_TOKEN = 'qs_...'; node ci/check-gate.mjs
```

종료 코드는 0 통과, 1 회귀, 2 점검하지 못함(토큰·연결 문제, 점검할 쿼리 없음)입니다. `QS_FAIL_ON=WARN`이면 경고도 실패로 봅니다. 기준이 없는 쿼리는 점검하지 않으며, 몇 개인지 경고로 알립니다. 다른 점검이 돌고 있으면 30초 간격으로 5번까지 다시 합니다. 토큰으로 받는 결과에는 파라미터 값이 없지만, 실패 사유에 DB 오류 원문이 담길 수 있으니 CI 로그를 누가 보는지 확인하세요. GitHub Actions 예시는 [ci/query-check.example.yml](../ci/query-check.example.yml)에 있습니다.

## 8. 서비스로 띄우기

HTTPS 프록시, 지표, 백업·복구는 [docs/operations.md](operations.md)를 봅니다.

`.env`를 채운 뒤 프로젝트 루트에서 실행합니다. 화면과 API가 한 컨테이너로 뜹니다.

```bash
docker compose -f docker/docker-compose.yml --profile app up -d --build
```

`http://localhost:8080`에서 `admin`과 `QS_PASSWORD`로 로그인한 뒤, **계정** 화면에서 사람마다 계정을 만듭니다. 임시 비밀번호는 본인이 처음 로그인할 때 바꿉니다.

관리자가 모두 로그인하지 못하게 되면 `QS_RESET_ADMIN=true`로 한 번 띄워 `admin` 비밀번호를 `QS_PASSWORD`로 되돌리고, 그 값을 지운 뒤 다시 띄웁니다.

 다른 PC에 열 때는 HTTPS를 처리하는 리버스 프록시를 앞에 두고 `X-Forwarded-Proto`를 넘깁니다. 이 헤더가 있어야 세션 쿠키에 `Secure`가 붙습니다.

접속 주소 헤더(`X-Forwarded-For`)는 지어낼 수 있어 기본으로는 읽지 않습니다. 이대로면 프록시 뒤의 모든 사용자가 한 주소로 보여 로그인 실패 제한을 함께 쓰고 작업 기록에도 프록시 주소가 남습니다. 프록시가 `X-Forwarded-For`를 덧붙이지 않고 **덮어쓰게** 한 뒤(nginx는 `proxy_set_header X-Forwarded-For $remote_addr;`), 앱에는 프록시로만 접속할 수 있게 하고 `QS_CLIENT_IP_HEADER=X-Forwarded-For`를 넣습니다.

| 환경변수 | 기본값(컨테이너) | 용도 |
|---|---|---|
| `QS_CHECK_CRON` | `0 7 * * * *` | 정기 점검 시각(초 분 시 일 월 요일, 한국 시간). `-`이면 끔. IDE로 실행할 때는 꺼져 있음 |
| `QS_ALERT_WEBHOOK_URL` | 없음 | 기본 팀의 정기 점검에서 상태가 바뀐 쿼리와 점검 중단을 알릴 Slack 수신 웹훅. 시간만 느려진 경고는 두 번 연속일 때, 실패는 바로 알림. 전송에 실패하면 다음 점검 때 다시 알림. SQL과 파라미터, 오류 원문은 보내지 않음 |
| `QS_BASE_URL` | `http://localhost:8080` | 사용자가 접속하는 화면 주소. 알림과 SSO에 씀 |
| `QS_RETENTION_DAYS` | `90` | 점검 이력 보관 일수. 매일 03:30에 지난 이력을 지움(기준과 마지막 점검은 남김). `0`이면 지우지 않음 |
| `QS_AUDIT_RETENTION_DAYS` | `365` | 작업 기록 보관 일수. `0`이면 지우지 않음 |
| `QS_PARALLEL_SERVERS` | `4` | 앱 한 대가 동시에 측정하는 DB 서버 수. 늘리면 도구 DB 연결도 늘어남 |
| `QS_RESET_ADMIN` | `false` | `admin` 비밀번호를 `QS_PASSWORD`로 되돌림 |
| `QS_SECRET_KEY` | 없음 | 팀의 DB 비밀번호와 웹훅 주소를 암호화하는 열쇠(32자 이상). 아래 "팀 나누기" 참고 |
| `QS_SSO_*` | 없음 | 아래 "SSO 연결" 참고 |
| `QS_CLIENT_IP_HEADER` | 없음 | 리버스 프록시가 사용자 주소를 담아 보내는 헤더. 위 설명 참고 |
| `QS_BIND`, `QS_PORT` | `127.0.0.1`, `8080` | 접속을 받을 주소와 포트 |
| `QS_TARGET_URL`, `QS_TARGET_SCHEMA`, `QS_SANDBOX_URL` | 없음, `sample`, 샘플 DB | 기본 팀의 DB를 화면 대신 환경변수로 정할 때 셋을 함께 씀. MySQL 8.4·MariaDB(`jdbc:mysql:` 주소)나 PostgreSQL의 JDBC 주소와 스키마이고, 샌드박스 주소는 **같은 인스턴스**여야 함. `QS_TARGET_URL`이 비어 있으면 **팀** 화면에서 연결. 컨테이너에서 샘플 DB를 쓰려면 주소를 `jdbc:mysql://sandbox-mysql:3306/sample`로 함 |

### 팀 나누기

회사나 팀마다 다른 DB를 감시하고 서로의 데이터를 볼 수 없게 나눕니다. 쿼리, 측정, 수정안, 검증, 시험, 작업 기록, 계정, 알림이 모두 팀별입니다. 한 팀만 쓰면 팀을 더 만들지 않고 기본 팀에 DB를 연결하면 됩니다.

| 권한 | 할 수 있는 일 |
|---|---|
| `VIEWER`, `EDITOR` | 자기 팀의 결과 보기, 등록·점검·검증 |
| `ADMIN` | 위에 더해 자기 팀의 계정, 작업 기록, 데이터 내보내기 |
| `OPERATOR` | 위에 더해 팀 만들기, 팀의 DB와 알림 연결, 모든 팀의 계정 관리. 처음 만드는 `admin`이 이 권한 |

1. `openssl rand -base64 32`로 만든 값을 `QS_SECRET_KEY`에 넣고 다시 띄웁니다. 서버가 여러 대면 모두 같은 값을 씁니다. 잃어버리면 팀마다 연결을 다시 입력해야 하므로, DB 백업과 다른 곳에 따로 보관합니다.
2. "우리 DB에 연결하기"처럼 팀의 스테이징 DB에 계정 두 개를 만듭니다. 팀마다 다른 인스턴스를 쓰고, 한 인스턴스를 나눠 쓰면 계정과 스키마를 팀마다 따로 만듭니다.
3. **팀** 화면에서 팀을 만들고 DB를 연결합니다. 저장하기 전에 실제로 접속해 권한을 확인합니다.
4. **계정** 화면에서 그 팀의 `ADMIN`을 만듭니다. 나머지 계정은 그 사람이 만듭니다.

- 처음부터 있는 기본 팀의 웹훅은 환경변수로 정합니다. DB는 `QS_TARGET_URL`이 있으면 그 값을 쓰고, 없으면 다른 팀처럼 화면에서 연결합니다. 샘플 DB를 쓰던 서버를 업그레이드하면 연결이 끊기므로, 계속 쓰려면 `QS_TARGET_URL`을 넣습니다. 업그레이드하면 지금까지의 데이터와 계정은 모두 기본 팀에 남고, 기존 `ADMIN`은 `OPERATOR`가 됩니다. 업그레이드한 뒤에는 모두 다시 로그인해야 합니다. 서버가 여러 대면 이전 버전을 모두 멈춘 뒤 띄웁니다.
- 계정 하나는 팀 하나에 속하며, 아이디는 전체에서 겹칠 수 없습니다.
- 팀은 지울 수 없습니다. 쓰지 않는 팀은 계정을 모두 중지합니다.
- 같은 DB 서버를 쓰는 팀끼리는 측정을 한 번에 하나씩 하고, DB 서버가 다르면 동시에 합니다. 한 DB 서버를 나눠 쓰면 다른 팀의 점검이 끝나기를 기다리거나 다시 눌러야 할 수 있습니다.

### SSO 연결

OpenID Connect를 지원하는 Microsoft Entra ID, Okta, Keycloak, Google Workspace 같은 서버에 웹 애플리케이션으로 등록합니다. 돌아오는 주소(redirect URI)는 `QS_BASE_URL` 뒤에 `/api/sso/callback`을 붙인 값입니다.

| 환경변수 | 용도 |
|---|---|
| `QS_SSO_ISSUER` | 발급자 주소. `/.well-known/openid-configuration` 앞부분까지. 비어 있으면 SSO를 쓰지 않음 |
| `QS_SSO_CLIENT_ID`, `QS_SSO_CLIENT_SECRET` | 등록하고 받은 값 |
| `QS_SSO_NAME` | 로그인 버튼에 적을 이름. 기본은 `회사 계정`. IDE로 실행하면서 `.env`에 한글을 적으면 깨지므로 환경변수로 줌 |
| `QS_SSO_DEFAULT_ROLE` | 처음 들어온 사람의 권한(`VIEWER`, `EDITOR`). 비어 있거나 팀이 둘 이상이면 **계정** 화면에서 승인해야 쓸 수 있음 |

- 우리 회사 사람만 들어올 수 있는 발급자를 쓰세요. Entra ID는 `common`이 아니라 회사 테넌트 주소를, Google은 동의 화면을 "내부"로 설정합니다. 그렇지 않으면 `QS_SSO_DEFAULT_ROLE`을 비워 둡니다.
- 회사 계정을 막아도 이 도구의 로그인은 최대 12시간 남습니다. 바로 끊으려면 **계정** 화면에서 중지합니다.
- 로그아웃은 이 도구에서만 됩니다. 회사 계정의 로그인은 남습니다.
- SSO 서버가 꺼져도 비밀번호 계정은 로그인할 수 있으므로 `admin`은 비상용으로 남겨 둡니다.

### 여러 대로 늘리기

같은 이미지를 같은 환경변수로 여러 대 띄우고 부하 분산기를 앞에 둡니다. 모두 같은 도구 DB를 봐야 하고, 같은 사용자를 한 서버로 고정할 필요는 없습니다. 상태 확인 주소는 `/actuator/health`입니다. 기본 `docker-compose.yml`은 한 대용입니다.

- 화면과 조회는 서버를 늘린 만큼 받습니다. 측정, 점검, 샌드박스 작업은 서로의 시간을 늘리지 않게 감시할 DB 서버마다 한 번에 하나만 돕니다. DB 서버는 주소가 아니라 `@@server_uuid`로 구분합니다. DB 서버가 달라도 같은 장비에서 돌면 서로 느려질 수 있습니다.
- 서버가 갑자기 꺼지면 그 서버가 하던 작업은 약 1분 뒤 실패로 바뀌고, 다시 실행할 수 있습니다.
- 도구 DB가 멈추면 모두 멈춥니다. 도구 DB는 자동 전환이 되는 관리형 MySQL을 쓰고, 읽기 전용 복제본이 아닌 주 서버에 연결합니다. 서버마다 연결을 최대 26개 씁니다(10개 + `QS_PARALLEL_SERVERS`의 4배). 팀의 DB에는 서버마다 계정별로 최대 3개를 씁니다.
- 서버 시계는 NTP로 맞춥니다. 5초 넘게 어긋나면 정기 점검이 두 번 돌 수 있습니다.

### 우리 DB에 연결하기

측정과 샌드박스는 테이블을 복제하고 느린 쿼리를 여러 번 실행합니다. **운영 DB에 직접 붙이지 말고**, 운영 데이터를 복원한 스테이징 인스턴스에 연결하세요. 그 인스턴스에 계정 두 개를 만듭니다.

```sql
CREATE USER 'qs_target'@'%' IDENTIFIED BY '...';   -- TARGET_MYSQL_PASSWORD
CREATE USER 'qs_sandbox'@'%' IDENTIFIED BY '...';  -- SANDBOX_MYSQL_PASSWORD
GRANT SELECT ON 내스키마.* TO 'qs_target'@'%';
GRANT SELECT ON 내스키마.* TO 'qs_sandbox'@'%';
GRANT ALL PRIVILEGES ON `sandbox\_%`.* TO 'qs_sandbox'@'%';
GRANT SELECT ON performance_schema.events_statements_history TO 'qs_target'@'%';
GRANT SELECT ON performance_schema.events_statements_summary_by_digest TO 'qs_target'@'%'; -- 진단
GRANT SELECT ON performance_schema.table_io_waits_summary_by_index_usage TO 'qs_target'@'%'; -- 미사용 인덱스
GRANT SELECT ON performance_schema.events_statements_history TO 'qs_sandbox'@'%';
```

#### 함수 인덱스 수정안

`LOWER`, `UPPER`, `TRIM`이나 날짜의 연·월·일·분기처럼 컬럼을 감싼 조건을 뜻을 바꾸지 않고 풀 수 없으면, 그 식 그대로 만드는 인덱스를 제안합니다(`CREATE INDEX … ON … ((lower(email)))`). MySQL 8.0.13 이상([함수 키 부분](https://dev.mysql.com/doc/refman/8.4/en/create-index.html))과 PostgreSQL([식 인덱스](https://www.postgresql.org/docs/current/indexes-expressional.html))에서만 냅니다. 샌드박스 실측을 통과해야 하며, 쓰기 비용이 늘어납니다. MariaDB, SQL Server, Oracle에는 내지 않습니다.

#### MariaDB에 연결하기

MariaDB 10.11, 11.4, 11.8에서 확인했습니다. **팀** 화면에서 DB 종류를 **MySQL · MariaDB**로 고르면 서버 버전으로 MariaDB를 알아봅니다. 계정은 위 MySQL과 같이 만들되, `events_statements_history` 권한 두 줄은 필요 없습니다.

- 읽은 행과 시간은 `ANALYZE FORMAT=JSON`의 값이라 `performance_schema` 없이 측정, 수정안, 샌드박스 검증, 시험, 슬로우 로그 가져오기가 됩니다.
- 실행 통계 진단과 미사용·통합 인덱스 점검은 서버를 `performance_schema=ON`으로 띄워야 합니다. MariaDB의 기본값은 OFF입니다.
- 인덱스 숨기기는 `INVISIBLE` 대신 `IGNORED`로 안내합니다.
- MariaDB는 `DATE(created_at) = '…'`처럼 일부 조건을 스스로 인덱스 범위로 풀어, 그런 재작성은 "개선 없음"으로 판정될 수 있습니다.
- 확인하지 않은 것: 10.11 이전 버전, TLS 접속, `sha256`·`ed25519` 같은 다른 인증 방식, 로컬 LLM 수정안, `docker/`의 샘플 DB를 MariaDB로 바꿔 띄우기.

#### 서버 인증서 확인 (MySQL·MariaDB·SQL Server·Oracle)

팀 화면에서 연결한 이 DB들은 서버 인증서를 Java의 신뢰 저장소로 확인합니다. 공인 CA가 발급한 인증서면 할 일이 없습니다. 사설 CA라면 그 CA를 신뢰 저장소에 넣고 지정합니다.

```bash
keytool -importcert -alias db-ca -file ca.pem -storetype PKCS12 -keystore qs-trust.p12
JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/path/qs-trust.p12 -Djavax.net.ssl.trustStorePassword=비밀번호"
```

이 저장소는 Java의 기본 저장소를 대신하므로, 웹훅처럼 다른 HTTPS 연결도 쓴다면 기본 저장소(`$JAVA_HOME/lib/security/cacerts`)를 복사해 거기에 CA를 더하세요. MySQL·MariaDB는 호스트 이름까지 확인하므로, 인증서의 이름(SAN)이 연결 화면에 적는 호스트와 같아야 합니다. MySQL이 스스로 만든 인증서는 통과하지 못합니다.

**업그레이드 주의:** 이전 버전에서 연결한 MySQL·MariaDB 팀은 인증서가 확인되지 않으면 업그레이드 뒤 접속에 실패합니다. CA를 위처럼 넣거나, 팀 화면에서 다시 연결하면서 **서버 인증서를 확인하지 않음**을 켜세요. 켠 연결은 감사 기록에 남습니다.

환경변수로 주는 접속 주소(기본 팀의 `QS_TARGET_URL`·`QS_SANDBOX_URL`, 도구 DB)와 PostgreSQL 연결은 아직 서버 인증서를 확인하지 않습니다.

#### SQL Server에 연결하기

SQL Server 2022(Developer 판)에서 확인했습니다. **팀** 화면에서 DB 종류를 SQL Server로 고르고 데이터베이스 이름과 스키마(보통 `dbo`)를 넣습니다. 대상 계정의 기본 스키마가 그 스키마여야 합니다.

```sql
CREATE LOGIN qs_target WITH PASSWORD = '대상-비밀번호';
CREATE LOGIN qs_sandbox WITH PASSWORD = '샌드박스-비밀번호';
GRANT CREATE ANY DATABASE TO qs_sandbox;  -- master에서. sandbox_* 데이터베이스를 만들고 지웁니다
USE 내데이터베이스;
CREATE USER qs_target FOR LOGIN qs_target;
CREATE USER qs_sandbox FOR LOGIN qs_sandbox;
GRANT SELECT ON SCHEMA::dbo TO qs_target;
GRANT SELECT ON SCHEMA::dbo TO qs_sandbox;
GRANT SHOWPLAN TO qs_target;
GRANT SHOWPLAN TO qs_sandbox;
```

- 되는 것: 쿼리 등록과 측정, 인덱스 수정안, 샌드박스 검증, 연결한 DB 진단(스키마와 감시 쿼리).
- **안 되는 것**: 쿼리 재작성 수정안, LLM 수정안, 실행 통계 진단, 미사용·통합 인덱스 점검, 스키마 변경 시험과 데이터 증가 시험, 슬로우 로그 가져오기, SQL Server 프로젝트 파일 진단.
- 읽은 행과 실행 계획은 `SET STATISTICS XML`의 값이고, 시간은 도구에서 잰 값이라 네트워크 시간이 들어갑니다.
- 샌드박스는 같은 서버에 `sandbox_*` 데이터베이스로 만듭니다. 필터 인덱스는 복제하지만 수정안을 따질 때 보지 않고, 외래 키와 트리거는 복제하지 않습니다.
- SQL Server에는 읽기 전용 연결이 없고 `;` 없이도 문장을 이어 쓸 수 있습니다. 도구가 쓰기 낱말을 막지만, 마지막 방어선은 대상 계정의 읽기 전용 권한입니다.
- 전송을 암호화하고 서버 인증서와 호스트 이름을 확인합니다. 시험용으로만 연결 화면의 **서버 인증서를 확인하지 않음**을 켤 수 있고, 켠 연결은 감사 기록에 남습니다.
- 확인하지 않은 것: 2019 이전 버전, Azure SQL, Windows 인증, 파티션 테이블, `dbo`가 아닌 스키마.
- 드라이버는 [Microsoft JDBC Driver](https://github.com/microsoft/mssql-jdbc)(MIT)입니다.

#### Oracle에 연결하기

Oracle AI Database 26ai Free(23.26, `database/free:latest-lite` 이미지)에서만 확인했습니다. **팀** 화면에서 DB 종류를 Oracle로 고르고, 서비스 이름(예: `FREEPDB1`)과 검사할 스키마를 넣습니다.

```sql
CREATE USER qs_target IDENTIFIED BY "대상-비밀번호";
CREATE USER qs_sandbox IDENTIFIED BY "샌드박스-비밀번호" QUOTA UNLIMITED ON 테이블스페이스;
GRANT CREATE SESSION TO qs_target, qs_sandbox;
GRANT CREATE TABLE TO qs_sandbox;
-- 검사할 테이블마다
GRANT SELECT ON 스키마.테이블 TO qs_target;
GRANT SELECT ON 스키마.테이블 TO qs_sandbox;
-- 실행 계획을 읽는 데 필요합니다
GRANT SELECT ON v_$session TO qs_target;
GRANT SELECT ON v_$session TO qs_sandbox;
GRANT SELECT ON v_$sql_plan_statistics_all TO qs_target;
GRANT SELECT ON v_$sql_plan_statistics_all TO qs_sandbox;
```

- 되는 것: 쿼리 등록과 측정, 인덱스 수정안, 샌드박스 검증, 연결한 DB 진단(스키마와 감시 쿼리).
- **안 되는 것**: 쿼리 재작성 수정안, LLM 수정안, 실행 통계 진단, 미사용·통합 인덱스 점검, 스키마 변경 시험과 데이터 증가 시험, 슬로우 로그 가져오기, Oracle 프로젝트 파일 진단, 대소문자를 섞어 따옴표로 만든 이름.
- 샌드박스는 새 스키마가 아니라 **샌드박스 계정 자신의 스키마**에 테이블을 복제합니다. 그 계정은 QuerySentinel만 쓰는 빈 계정이어야 하며, 다른 테이블이 있으면 연결을 거부합니다. 지우는 것은 표시해 둔 복제본뿐입니다.
- 전체 스캔에서 읽은 행은 테이블 통계의 행 수로 셉니다. 통계가 오래됐으면 달라집니다. 시간은 도구에서 잰 값이라 네트워크 시간이 들어갑니다.
- 외래 키와 트리거는 복제하지 않고, 비트맵·도메인 인덱스는 보지 않습니다.
- Oracle의 조회문은 함수로 밖에 영향을 줄 수 있습니다. 도구가 `DBMS_`, `UTL_` 같은 내장 패키지와 DB 링크를 막지만, 마지막 방어선은 대상 계정의 권한입니다.
- 기본은 TCPS(TLS, 보통 2484 포트)이며 서버 인증서와 호스트 이름을 확인합니다. 서버 리스너에 TCPS를 설정해야 합니다. 시험용으로만 연결 화면의 **암호화 없이 연결**(보통 1521)을 켤 수 있고, 켠 연결은 감사 기록에 남습니다. Oracle 네이티브 네트워크 암호화(NNE)와 클라이언트 인증서(mTLS, 지갑)는 지원하거나 확인하지 않았습니다.
- 확인하지 않은 것: 19c 등 이전 버전, Enterprise·Autonomous, RAC, 파티션 테이블.
- 드라이버는 Oracle JDBC(`ojdbc11`)이며 [Oracle 무료 배포 약관(FUTC)](https://www.oracle.com/downloads/licenses/oracle-free-license.html)을 따릅니다. jar를 배포할 때는 그 안의 `META-INF/license.txt`를 함께 두고, 드라이버에 따로 요금을 받지 않아야 합니다.

#### PostgreSQL에 연결하기

PostgreSQL 17에서 확인했습니다. **팀** 화면에서 DB 종류를 PostgreSQL로 고르고 데이터베이스 이름과 스키마(보통 `public`)를 넣습니다. 계정은 감시할 데이터베이스에서 관리자로 만듭니다.

```sql
CREATE ROLE qs_target LOGIN PASSWORD '대상-비밀번호';
CREATE ROLE qs_sandbox LOGIN PASSWORD '샌드박스-비밀번호';
GRANT USAGE ON SCHEMA public TO qs_target, qs_sandbox;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO qs_target, qs_sandbox;
GRANT CREATE ON DATABASE 내데이터베이스 TO qs_sandbox; -- sandbox_* 스키마를 만들고 지웁니다
-- 진단(선택). shared_preload_libraries에 pg_stat_statements가 있어야 합니다
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
GRANT pg_read_all_stats TO qs_target;
```

- 읽은 행과 시간은 `EXPLAIN (ANALYZE)`의 값입니다. 대상 계정의 접속은 모두 읽기 전용으로 엽니다.
- 샌드박스는 같은 데이터베이스에 `sandbox_*` 스키마로 만들고, 검증이 끝나면 지웁니다.
- 재작성한 쿼리는 MySQL처럼 지금 있는 데이터와, 조건의 경계값과 NULL로 채운 작은 테이블에서 결과를 비교합니다. 모든 경우를 증명하는 것은 아닙니다.
- 할 수 없는 것: 로그 파일 가져오기, 파티션 테이블의 검증, `$$`나 `E''` 문자열이 있는 쿼리, 대문자가 섞인 이름의 테이블. GIN 같은 btree가 아닌 인덱스는 중복이나 수정안을 따질 때 보지 않습니다.

### 백업과 복구

계정, 쿼리, 이력은 모두 도구 DB에 있습니다. 매일, 그리고 **업데이트 전에** 백업하세요. 스키마 변경은 앱이 뜰 때 Flyway가 적용하며 거꾸로 돌리는 스크립트가 없어, 되돌리려면 백업을 복구해야 합니다. 명령은 [docs/operations.md](operations.md#백업과-복구-도구-db)를 따릅니다.


### 알아 둘 한계

- 팀의 데이터는 같은 도구 DB에 팀 번호로 나눠 저장합니다. 도구 DB나 서버를 관리하는 사람은 모든 팀의 데이터를 볼 수 있으므로, 물리적으로 나눠야 하면 따로 띄웁니다.
- 쿼리 파라미터는 도구 DB에 그대로 저장되고 로그인한 사람에게 보입니다. 개인정보 대신 분포가 비슷한 가짜 값을 등록하세요.
- SAML, 그룹에 따른 자동 권한 부여, 계정 자동 회수(SCIM)는 지원하지 않습니다.

## 9. 포트 정리

| 서비스 | 로컬 포트 |
|---|---:|
| Frontend (Vite) | `5173` |
| Backend (Spring Boot) | `8081` |
| 배포 이미지 (`--profile app`) | `8080` |
| 도구 MySQL | `3308` |
| 샌드박스 MySQL | `3309` |
| Ollama (`--profile llm`일 때만) | `11434` |

다른 프로그램이 같은 포트를 쓰면 충돌합니다. 도구 MySQL 포트를 바꾸려면 `docker/docker-compose.yml`의 호스트 포트와 `backend/src/main/resources/application.properties`의 JDBC URL 포트를 **같이** 바꿔야 합니다.

```yaml
ports:
  - "127.0.0.1:3309:3306"
```

```properties
spring.datasource.url=jdbc:mysql://localhost:3309/querysentinel?serverTimezone=Asia/Seoul&characterEncoding=UTF-8
```

## 10. MySQL 접속 확인

```powershell
docker exec -it querysentinel-mysql mysql -uqs_app -p querysentinel
docker exec -it querysentinel-sandbox-mysql mysql -uqs_target -p sample
```

비밀번호는 각각 `.env`의 `MYSQL_PASSWORD`, `TARGET_MYSQL_PASSWORD`와 같아야 합니다.

## 아직 정하지 않은 것

- 로컬 LLM 모델 선택 (`qwen2.5-coder:7b`는 임시 선택)
