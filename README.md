# QuerySentinel

PR/CI 단계에서 **쿼리 성능 회귀를 자동으로 잡고, 고치는 방법까지 검증해서 보여주는** 대시보드형 플랫폼입니다.

기존 도구는 "쿼리가 느려졌다"까지만 알려줍니다. QuerySentinel은 아래까지 알려주는 것을 목표로 합니다.

- **왜** 느려졌는지 (실행 계획 전후 비교)
- **무엇으로** 고칠지 (실행 가능한 DDL/쿼리 수정안, 로컬 LLM이 생성)
- 고치면 **실제로 얼마나** 빨라지는지 (샌드박스 DB에 적용해 재측정한 실측값)

> 의도와 범위의 상세 내용은 [docs/intent/query-regression-platform.md](docs/intent/query-regression-platform.md)를 봅니다.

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
5. 로컬 LLM이 근거(EXPLAIN)와 함께 구체적인 수정안 생성
        ↓
6. 수정안을 샌드박스 DB에 적용 → 재측정 → 실측 개선 폭 표시
```

수정안은 자동으로 적용하지 않고, 근거와 함께 사람에게 보여줍니다.

- 인덱스 추가, 쿼리 재작성: 샌드박스에서 실측 검증합니다.
- Redis 캐싱: `EXPLAIN` 재측정으로 효과를 검증할 수 없으므로, 1차에서는 근거 기반 설명으로만 제시합니다.

## 1차 완성 기준

샘플 앱에서 인덱스를 지우면 아래가 끝까지 동작하는 데모입니다.

1. 대시보드 요약에 '실패'로 표시된다.
2. 쿼리를 누르면 실행 계획, 시간, 조회 행 수의 전후 비교가 보인다.
3. 로컬 LLM이 실행 가능한 수정안과 근거를 낸다.
4. 샌드박스에서 적용·재측정한 실측 결과가 함께 표시된다.

5. 합성 데이터셋과 평가 세트로 기본 모델과 파인튜닝 모델을 비교한 결과가 문서로 남는다. (학습은 RunPod GPU 사용 가능, 외부에는 합성 데이터만 올림)

1차에서 하지 않는 것: GitHub PR 연동, 운영 DB 직접 연결과 상시 감시, MySQL 외 DB, 수정안 자동 적용, 실제 기업 데이터로 하는 학습, 재학습 자동화, 다중 사용자·권한 관리.

## Tech Stack

- Backend: Spring Boot 4.0.9, Java 21, Gradle
- Frontend: React 19, Vite
- Database: MySQL 8.4 (도구 DB와 샌드박스 DB를 분리)
- ORM: Spring Data JPA / Hibernate
- Local LLM: Ollama (모델은 미정)
- Container: Docker Compose

## Project Structure

```text
QuerySentinel/
├── backend/                 # Spring Boot (측정·비교·판정·LLM 연동 API)
├── frontend/                # React + Vite (대시보드)
├── sample-app/              # 검증 대상 샘플 앱 (인덱스를 지우는 데모용)
├── docker/
│   └── docker-compose.yml   # 도구 MySQL, 샌드박스 MySQL, Ollama(선택)
├── docs/
│   └── intent/              # 확정된 의도와 범위
├── .env.example             # 환경변수 예시
└── .gitignore
```

## 아키텍처

```text
 sample-app ──(쿼리)──▶ backend ──▶ 도구 MySQL (:3308)   쿼리·측정 결과·수정안 이력
                          │
                          ├──────▶ 샌드박스 MySQL (:3309) 수정안 적용·재측정 (도구 DB와 분리)
                          │
                          └──────▶ Ollama (:11434)        수정안 생성 (로컬 LLM)
 frontend ◀──(REST)────── backend
```

샌드박스 DB를 분리한 이유는 LLM이 낸 수정안(인덱스 추가 등)이 도구 자신의 데이터에 영향을 주지 못하게 하기 위해서입니다.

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

실제 비밀번호가 포함된 `.env`는 Git에 올리지 않습니다. 프로젝트 루트에서 `.env.example`을 복사해 `.env`를 만듭니다.

```powershell
Copy-Item .env.example .env
```

`.env`를 열고 비밀번호를 본인이 쓸 값으로 바꿉니다.

| 변수 | 용도 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | 도구 DB root 비밀번호 |
| `MYSQL_PASSWORD` | Spring Boot가 쓰는 `qs_app` 계정 비밀번호 |
| `SANDBOX_MYSQL_ROOT_PASSWORD` | 샌드박스 DB root 비밀번호 |
| `SANDBOX_MYSQL_PASSWORD` | 샌드박스 DB `qs_sandbox` 계정 비밀번호 |

> MySQL 컨테이너를 처음 만들 때 `.env` 값으로 계정이 생성됩니다.
> 이미 볼륨이 생긴 뒤에 비밀번호만 바꾸면 기존 DB 계정 비밀번호는 바뀌지 않습니다.
> 바꾸려면 볼륨을 지우고 다시 만들어야 합니다 (`docker compose -f docker/docker-compose.yml down -v`, 저장된 데이터가 모두 삭제됩니다).

## 4. DB 실행

프로젝트 루트에서 실행합니다.

```powershell
docker compose -f docker/docker-compose.yml up -d
```

로컬 LLM(Ollama)까지 함께 띄울 때는 `--profile llm`을 붙입니다.

```powershell
docker compose -f docker/docker-compose.yml --profile llm up -d
```

상태 확인:

```powershell
docker compose -f docker/docker-compose.yml ps
```

| 항목 | 도구 DB | 샌드박스 DB |
|---|---|---|
| Host | `localhost` | `localhost` |
| Port | `3308` | `3309` |
| Database | `querysentinel` | `sample` |
| User | `qs_app` | `qs_sandbox` |
| Password | `.env`의 `MYSQL_PASSWORD` | `.env`의 `SANDBOX_MYSQL_PASSWORD` |

컨테이너 내부 포트는 둘 다 `3306`이고, 로컬 PC에서는 위 포트로 접근합니다.

## 5. Backend 실행

Backend는 도구 DB에 아래 설정으로 접속합니다.

```properties
spring.datasource.url=jdbc:mysql://localhost:3308/querysentinel
spring.datasource.username=qs_app
spring.datasource.password=${MYSQL_PASSWORD}
server.port=8081
```

Backend 주소: `http://localhost:8081`

### IntelliJ에서 실행하는 경우

`backend/src/main/java/.../BackendApplication.java`를 열고 초록색 실행 버튼으로 실행합니다.
Run Configuration의 **Environment variables**에 다음을 추가합니다.

```text
MYSQL_PASSWORD=본인의_.env와_동일한_비밀번호
```

> IntelliJ의 실행 버튼은 루트의 `.env`를 자동으로 읽지 않으므로 환경변수를 직접 등록해야 합니다.
> 비밀번호는 GitHub에 커밋하지 않습니다.

### Gradle로 실행하는 경우

```powershell
cd backend
.\gradlew.bat bootRun
```

Gradle 실행 시에도 `MYSQL_PASSWORD` 환경변수가 필요합니다.

## 6. Frontend 실행

```powershell
cd frontend
npm install
npm run dev
```

Vite 개발 서버: `http://localhost:5173`

## 7. 전체 실행 순서

```text
1. Git clone
      ↓
2. .env.example → .env 복사 후 비밀번호 설정
      ↓
3. Docker Desktop 실행
      ↓
4. docker compose up -d (필요하면 --profile llm)
      ↓
5. IntelliJ에서 MYSQL_PASSWORD 환경변수 등록 후 BackendApplication 실행
      ↓
6. frontend에서 npm install → npm run dev
```

## 8. 포트 정리

| 서비스 | 로컬 포트 |
|---|---:|
| Frontend (Vite) | `5173` |
| Backend (Spring Boot) | `8081` |
| 도구 MySQL | `3308` |
| 샌드박스 MySQL | `3309` |
| Ollama (`--profile llm`일 때만) | `11434` |

다른 프로그램이 같은 포트를 쓰면 충돌합니다. 도구 MySQL 포트를 바꾸려면 `docker/docker-compose.yml`의 호스트 포트와 `backend/src/main/resources/application.properties`의 JDBC URL 포트를 **같이** 바꿔야 합니다.

```yaml
ports:
  - "3309:3306"
```

```properties
spring.datasource.url=jdbc:mysql://localhost:3309/querysentinel?serverTimezone=Asia/Seoul&characterEncoding=UTF-8
```

## 9. MySQL 접속 확인

```powershell
docker exec -it querysentinel-mysql mysql -uqs_app -p querysentinel
docker exec -it querysentinel-sandbox-mysql mysql -uqs_sandbox -p sample
```

비밀번호는 각각 `.env`의 `MYSQL_PASSWORD`, `SANDBOX_MYSQL_PASSWORD`와 같아야 합니다.

## 아직 정하지 않은 것

- 검증 대상 쿼리를 어떻게 수집할지 (직접 등록 / 테스트 중 수집)
- 로컬 LLM 모델 선택과 실행 방식 (Ollama는 임시 선택)
- 기준(baseline)과 비교해 '경고'와 '실패'를 가르는 임계값
