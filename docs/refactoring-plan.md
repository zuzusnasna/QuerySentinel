# 패키지 구조·클린코드 정리 계획 (1단계)

기준: `3fb11fa`. 다른 브랜치가 통합되면 2단계에서 수치와 대상을 다시 맞춘 뒤 적용한다.
원칙: 동작·API·DB 스키마 변경 없음, 추측성 추상화 없음, 테스트 약화 없음.

## 1. 현재 패키지 의존 관계

| 패키지 | 파일 | 줄 | 의존하는 패키지 |
|---|---:|---:|---|
| common | 14 | 811 | query |
| audit | 3 | 158 | account |
| account | 11 | 844 | audit, common, team |
| team | 10 | 769 | audit, common |
| security | 7 | 434 | account, audit, common |
| query | 8 | 542 | audit, common, team |
| measure | 13 | 992 | common, query |
| advisor | 41 | 6856 | audit, common, measure, query, team |
| judge | 11 | 570 | common, measure, query, team |
| schema | 3 | 259 | common, measure, query, team |
| slowlog | 4 | 482 | audit, common, query, team |
| schedule | 7 | 582 | audit, common, judge, query, team |
| diagnose | 22 | 2787 | advisor, audit, common, measure, query, schema, team |
| sandbox | 17 | 2197 | advisor, common, judge, measure, query, team |
| experiment | 6 | 623 | audit, common, judge, measure, query, sandbox, team |
| dashboard | 4 | 314 | advisor, common, judge, measure, query, schedule, team |
| dataset | 1 | 82 | advisor, measure, query, sandbox, team |

`advisor → sandbox` 의존은 없다. 큰 흐름은 한 방향이고, 거꾸로 가는 곳은 두 곳이다.

- `common → query`: `common/PostgresSyntax`, `Engine`이 `query.InvalidSqlException`을 던진다. 예외를 `common`으로 옮기면 끊긴다.
- `account ↔ audit`: `AuditFilter`·`AuditController`가 `LoginUser`를, `AccountController`가 `AuditLog`를 쓴다. 끊으려면 인터페이스를 새로 만들어야 해서 **그대로 둔다**.

## 2. 큰 파일과 책임이 섞인 클래스

500줄을 넘는 파일은 `frontend/src/test/App.test.jsx`(519줄) 하나다. `advisor/QueryShapeAnalyzer`(500줄)는 경계에 있다. 통합 후 넘으면 `condition`~`numberCompared`의 조건 해석을 분리하고, 넘지 않으면 둔다.

| 대상 | 섞인 책임 | 제안 |
|---|---|---|
| `advisor/LlmExactHints`, `LlmTimeHints`, `LlmPostgresHints` | 뜻이 같은 조건으로 바꾸는 치환과, LLM에 보낼 영어 힌트 문장. 규칙 쪽 `TimeConditions.existing`이 `Llm*.same`을 부른다 | 치환(`same`, `bare`, `week`)을 `Llm` 이름이 아닌 클래스로 분리 |
| `advisor/LlmUsageHints` | `add` 한 메서드가 힌트 9종 정도를 차례로 만든다 | 힌트 종류별 private 메서드로 분리 (출력 순서 유지) |
| `advisor/LlmAdvisor` (273줄) | 질문 조립(`question`, `createTable`, `planTable`), LLM 호출, 답 검증(`read`, `columns`) | 질문 조립만 `LlmPrompt`로 분리 |
| `sandbox/RewriteCheck` (338줄) | 결과 비교, SQL 문자열 검사, 검사용 무작위 데이터 채우기 | 데이터 채우기(`fill`, `value`, `random`, `columns`)를 별도 클래스로 분리 |
| `experiment/ExperimentService` (260줄) | 작업 접수·실행과 DDL 입력 해석(`postgresChange`, `tableOf`) | 해석을 `SchemaChange` 쪽으로 이동 |
| `schema/SchemaController`, `dashboard/DashboardController` | 엔드포인트와 조회·판정(`readers`, `latest`, `judged`) | 통합 후에도 늘어 있으면 서비스로 분리, 아니면 둠 |

`UsersPage.jsx`(300줄), `TeamsPage.jsx`(226줄)는 한 파일에 작은 컴포넌트가 여럿이지만 화면 하나의 책임이라 나누지 않는다.

## 3. 중복 (`advisor`, 코드로 확인함)

| 중복 | 위치 | 처리 |
|---|---|---|
| 비교 연산자 뒤집기 표 `FLIPPED` | `Condition`, `LlmTimeHints`(동일), `LlmPostgresHints`(`=` 없음) | `Condition.FLIPPED` 하나로. PostgreSQL 쪽은 `=`에서 `moved`로 들어가지 않는지 확인 후 적용 |
| `moved(moment, count, unit)` | `TimeConditions`, `LlmTimeHints` (본문 동일) | 하나로 |
| 괄호 벗기기 `plain` | `Condition`, `PartialIndexes`, `LlmPostgresHints` (본문 동일) | `Condition.plain` 하나로 |
| AND·괄호를 따라 내려가는 순회 | `LlmShapeHints.conditions`, `LlmExactHints.add`, `LlmPostgresHints.add` | 치환 분리 때 순회 한 곳으로. 힌트 추가 순서를 유지할 수 있을 때만 |
| `BIG_OFFSET = 10_000` | `LlmHints`, `LlmShapeHints` | 하나로 |
| `pattern(regex)` 도우미 | `LlmHints`, `LlmUsageHints` | 하나로 |

`TimeConditions.literal`과 `LlmPostgresHints.text`는 자정 처리 방식이 달라 합치지 않는다. 힌트 클래스들은 다루는 원인이 서로 달라 한 클래스나 공통 인터페이스로 묶지 않는다.
`advisor` 밖에서는 `measurement(Long id)` 도우미가 `SuggestionController`, `LlmFixService`, `DatasetController`에 비슷하게 있으나 한두 줄이라 둔다.

## 4. 제안 패키지 구조

`advisor`만 나눈다. 41개 파일, 6856줄로 다른 패키지와 차이가 크다.

```
advisor/        SuggestionService, Suggestion, SuggestionRepository, SuggestionGuard,
                AppliedFixes, Draft, AdvisorInput
advisor/sql/    QueryShapeAnalyzer, TableUsage, Condition, ConditionRewriter, ConditionScan,
                LogicConditions, NumberConditions, TextConditions, TimeConditions,
                TimePartPairs, PartialIndexes, IndexDdl, 분리한 치환 클래스
advisor/rule/   RuleAdvisor, RewriteRule, IndexRule, OrRule, CacheRule, StructureRule,
                SubqueryRule, RowPrediction, StaticReview, StaticIssue
advisor/llm/    LlmAdvisor, LlmPrompt, OllamaClient, Llm*Hints, LlmAttempt, LlmException,
                LlmSwitch, LlmSwitchController
```

- 의존 방향: `sql`은 `rule`·`llm`을 모른다. `llm`은 `sql`만 쓴다.
- `Draft`·`Suggestion.Type` 때문에 `advisor`와 하위 패키지 사이에는 양방향 참조가 남는다. 이를 없애려고 타입을 새로 만들지 않는다.
- 비용: 지금 package-private인 클래스·메서드 상당수가 `public`이 된다. 2단계에서 그 수가 지나치면 `llm`과 `sql`만 나누거나 이동을 보류한다.

나머지는 옮기지 않는다.

- `account`: `LoginUser`, `SsoUser`가 JDBC 세션에 직렬화돼 저장된다. 패키지를 바꾸면 기존 로그인 세션을 읽지 못한다.
- `sandbox/SuggestionController`: `advisor`로 옮기면 `advisor ↔ sandbox` 순환이 생긴다.
- `diagnose`(22개): 한 가지 기능이라 지금은 나누지 않는다.

## 5. 이동·분리 순서

한 단계에 커밋 하나. 이동 커밋과 내용 변경 커밋을 섞지 않는다.

0. 통합 브랜치를 가져오고, 전체 검증을 돌려 기준 결과(테스트 수 포함)를 남긴다. 평가 사례의 LLM 질문 출력도 저장한다.
1. `InvalidSqlException`을 `common`으로 이동.
2. 3절의 중복 제거.
3. 치환과 힌트 문장 분리.
4. 메서드·클래스 분리: `LlmUsageHints.add`, `LlmPrompt`, `RewriteCheck`, `ExperimentService`.
5. `git mv`로 `advisor/sql` → `advisor/llm` → `advisor/rule` 순서로 이동. 테스트도 같은 구조로 이동.
6. `App.test.jsx`를 `describe` 묶음 기준으로 분리 (테스트 내용은 그대로, 개수 확인).
7. 문서의 클래스·경로 이름 갱신 (`ml/eval/README.md` 등).

## 6. 위험

| 위험 | 대응 |
|---|---|
| 힌트 문장이나 순서가 바뀌면 컴파일은 되지만 LLM 답 품질이 달라진다 | 0단계에 저장한 질문 출력과 글자 단위로 비교 |
| `ml/eval/live/bridge.py`가 `com.querysentinel.advisor.LlmBridge`를 문자열로 부른다. `LlmBridge`, `PostgresBridge`는 package-private 클래스를 쓴다 | 5단계에서 브리지를 새 패키지로 옮기면 파이썬 경로도 같이 바꾸고 `python bridge.py`로 확인 |
| 가시성이 넓어진다 | 필요한 것만 `public`, 수가 많으면 이동 범위 축소 |
| 다른 브랜치가 `advisor`를 크게 바꿔 이 계획이 낡는다 | 2단계에서 2~4절을 다시 측정 |
| JPA 엔티티 이동 | 클래스 이름은 그대로라 테이블 이름은 유지된다. 테스트의 스키마 검증으로 확인 |

## 7. 검증

각 단계마다:

```powershell
cd backend; .\gradlew.bat test
```

```powershell
cd frontend; npm run lint; npm test; npm run build
```

- 백엔드 테스트는 Testcontainers를 쓰므로 Docker가 필요하다.
- `RealLlmTests`는 `QS_REAL_LLM=true`일 때만 돈다. 돌리지 않으면 보고에 적는다.
- 테스트 수가 0단계보다 줄지 않았는지 확인한다.
- 이동 커밋은 `git diff -M --stat`으로 이름 변경과 `package`·`import`·가시성 변경뿐인지 확인한다.

1단계에서는 코드를 고치지 않았고 빌드와 테스트도 돌리지 않았다.
