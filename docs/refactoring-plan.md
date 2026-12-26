# 패키지 구조·클린코드 정리

통합 브랜치(`f4e7fba`)를 기준으로 적용했다. 원칙: 동작·API·DB 스키마 변경 없음, 추측성 추상화 없음, 테스트 약화 없음.

## 적용한 것

| 내용 | 결과 |
|---|---|
| `InvalidSqlException`을 `common`으로 이동 | `common → query` 의존 제거 |
| `advisor`의 중복 제거 | `FLIPPED`, `moved`, 괄호 벗기기, AND 순회(`Condition.conjuncts`), `BIG_OFFSET`, `pattern` |
| 같은 뜻의 조건 치환과 LLM 힌트 문장 분리 | `MysqlEquivalents`, `PostgresEquivalents` 신설, `LlmPostgresHints` 제거 |
| `QueryShapeAnalyzer`(546줄) 분리 | 조건 해석을 `ConditionAnalyzer`로 |
| `LlmUsageHints.add` 분리 | 힌트 종류별 메서드, 부르는 순서 유지 |
| `LlmAdvisor`의 질문 조립 분리 | `LlmPrompt` |
| `RewriteCheck`의 검사 데이터 채우기 분리 | `MysqlEdgeRows` (`PostgresEdgeRows`와 대응) |
| Ollama 연결부 이동 | `advisor/ollama`: `OllamaClient`, `LlmSwitch`, `LlmSwitchController`, `LlmException` |
| `App.test.jsx`(536줄) 분리 | 로그인·계정 테스트를 `auth.test.jsx`로 |

500줄을 넘는 소스·테스트 파일(`.java`, `.js`, `.jsx`, `.css`)은 없다.

## 하지 않은 것과 이유

- **`advisor`를 `sql`/`rule`/`llm`으로 나누기.** 지금 package-private인 타입 약 15개와 멤버 약 81개를 `public`으로 열어야 하고(정규식으로 센 추정치), `TableUsage`의 가변 필드도 포함된다. 폴더는 나뉘지만 캡슐화가 약해진다. `llm`만 나눠도 타입 8개, 멤버 40개다. `advisor`는 41개 파일이 그대로 한 패키지에 있다. 나누려면 먼저 `TableUsage`를 읽기 전용으로 바꾸는 설계 변경이 필요하다.
- **`ExperimentService`의 DDL 해석 이동.** `tableOf`가 대상 DB를 읽어서, 값 객체인 `SchemaChange`로 옮기면 입출력이 섞인다.
- **`SchemaController`, `DashboardController`의 서비스 분리.** 각각 200줄 안팎이고 인덱스 분석은 이미 `IndexAnalyzer`에 있다.
- **`account` 이동.** `LoginUser`, `SsoUser`가 JDBC 세션에 직렬화돼 있다.
- **`account ↔ audit` 순환.** 끊으려면 인터페이스를 새로 만들어야 한다.

## 검증

단계마다 `gradlew test`, `npm run lint`, `npm test`, `npm run build`를 돌렸다.

`ml/eval/live/cases*.json` 가운데 테이블과 실행 계획이 있는 450문항을 `LlmBridge`에 넣어, 규칙 수정안과 LLM 질문 1800건을 정리 전후로 글자 단위로 비교했다. 4건은 전후 모두 같은 오류를 낸다. 이 비교는 LLM의 답을 읽는 `read`와 실제 DB가 필요한 `check`, PostgreSQL 브리지(`pg*`)를 다루지 않는다.
