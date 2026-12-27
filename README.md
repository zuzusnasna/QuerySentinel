# QuerySentinel

느린 쿼리를 찾고, 고치는 방법을 알려 주는 개인 프로젝트입니다.

## 시작하기

1. [Docker Desktop](https://www.docker.com/products/docker-desktop/)을 설치합니다.
2. 이 저장소를 내려받아 `start.cmd`를 더블클릭합니다.
3. 브라우저가 열리면 로그인합니다. 아이디는 `admin`, 비밀번호는 처음 실행할 때 창에 표시됩니다(`.env`의 `QS_PASSWORD`).

설정 파일은 알아서 만들어집니다. 처음 실행은 몇 분 걸립니다. Windows가 아니면 [사용 안내](docs/guide.md)를 봅니다.

## 쓰는 법

- **진단** 화면에 프로젝트 zip이나 `.sql` 파일을 올리면, 느려질 쿼리와 인덱스 문제를 고칠 SQL과 함께 보여 줍니다. DB 연결 없이 됩니다.
- **팀** 화면에서 DB를 연결하면 실제 시간을 재고, 수정안을 격리된 임시 스키마에서 검증하고, 느려진 쿼리를 감시합니다. 운영 DB가 아닌 복제본을 연결하세요.

## 스택

Java 21 · Spring Boot 4.0 · React 19 · MySQL 8.4 · Docker. 점검 대상은 MySQL, MariaDB, PostgreSQL, SQL Server·Oracle(일부 기능)입니다.

## 성능

LLM 없이 규칙만으로, 직접 만든 문제를 푼 결과입니다. 실제 서비스에서는 더 낮을 수 있습니다.

| 문제 세트 | 해결 |
|---|---|
| MySQL (개발용) | 223/242 |
| PostgreSQL (개발용) | 113/116 |
| 처음 보는 서비스형 문제 (MySQL + PostgreSQL) | 121/139 |
| 처음 보는 어려운 문제 | 32/49 |

측정 조건과 나머지 수치는 [성능 수치](docs/performance.md)에 있습니다.

## 문서

[사용 안내](docs/guide.md) · [운영](docs/operations.md) · [성능 수치](docs/performance.md)
