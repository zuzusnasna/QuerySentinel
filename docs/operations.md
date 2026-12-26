# 운영

명령은 저장소 루트에서 실행합니다. 아래의 값은 모두 `.env`에 넣습니다.

## HTTPS (`--profile tls`)

```powershell
docker compose -f docker/docker-compose.yml --env-file .env --profile tls up -d --build
```

Caddy가 HTTPS를 받아 app으로 넘깁니다. `tls` 프로필만 붙여도 app이 함께 뜹니다.

| 값 | 기본값 | 설명 |
|----|--------|------|
| `QS_DOMAIN` | `localhost` | 접속할 도메인 |
| `QS_TLS` | `internal` | `internal`(자체 서명, 브라우저 경고가 납니다), 이메일 주소(공인 인증서 자동 발급), `/certs/fullchain.pem /certs/privkey.pem`(가진 인증서) |
| `QS_CERT_DIR` | `./certs`(`docker/certs`) | 인증서 파일을 둔 폴더. 상대 경로는 `docker/` 기준 |
| `QS_TLS_BIND` | `127.0.0.1` | 다른 PC에서 접속하게 하려면 `0.0.0.0` |
| `QS_HTTP_PORT`, `QS_HTTPS_PORT` | `80`, `443` | 공인 인증서 자동 발급은 이 기본 포트가 외부에서 열려 있어야 합니다 |
| `QS_BASE_URL` | `http://localhost:8080` | `https://도메인`으로 바꿉니다. 알림 링크와 SSO 돌아오는 주소에 씁니다 |

`QS_BIND`는 비워 둡니다(app의 8080은 이 서버에서만 열립니다).

## 지표

`/actuator/metrics`는 OPERATOR로 로그인한 브라우저에서만 볼 수 있습니다. 로그인하지 않으면 401, 다른 역할은 403입니다.

| 이름 | 내용 |
|------|------|
| `querysentinel.jobs` | 기다리거나 도는 작업 수. `kind`(verification, experiment, llm), `status`(pending, running) |
| `querysentinel.measure` | 측정 횟수와 걸린 시간(차례를 기다린 시간 제외). `outcome`(success, failure). 서버를 다시 띄우면 0부터 셉니다 |
| `tasks.scheduled.execution`, `http.server.requests`, `jvm.*`, `hikaricp.*` | Spring Boot 기본 지표 |

예: `/actuator/metrics/querysentinel.jobs?tag=kind:llm`

## 백업과 복구 (도구 DB)

`sh`가 필요합니다. Windows에서는 Git Bash에서 실행합니다.

```sh
sh docker/backup.sh                          # backups/querysentinel-날짜-시각.sql.gz
sh docker/restore.sh --check backups/파일.sql.gz   # 임시 DB에 넣어 테이블별 행 수 확인. 원본은 그대로
```

실제 복구는 도구 DB를 지우고 백업 내용으로 바꿉니다. 먼저 app(또는 직접 띄운 백엔드)을 끄고, 지금 상태를 한 번 더 백업합니다.

```sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app stop app
sh docker/backup.sh
sh docker/restore.sh --yes backups/파일.sql.gz
docker compose -f docker/docker-compose.yml --env-file .env --profile app start app
```

- 프로젝트 이름을 바꿔 띄웠다면 `COMPOSE_PROJECT_NAME`을 같이 줍니다.
- 백업에는 비밀번호 해시와 저장한 쿼리가 들어 있으니 접근을 제한하고, 다른 장비에 옮겨 둡니다.
- `QS_SECRET_KEY`는 백업에 없습니다. 따로 보관해야 팀 DB 연결을 복구할 수 있습니다.
- 예약 실행과 오래된 백업 삭제는 하지 않습니다. 서버의 cron 등에 맡깁니다.

## 이미지

`.github/workflows/image.yml`은 이미지가 빌드되는지만 확인하고 게시하지 않습니다. 레지스트리를 정하면 `QS_IMAGE`에 이미지 이름을 넣습니다.

Ollama와 Caddy 이미지는 `docker/docker-compose.yml`에 버전을 고정했습니다. 올릴 때는 태그를 바꿉니다.

## 커버리지

`cd backend; .\gradlew.bat test`를 실행하면 `backend/build/reports/jacoco/test/html/index.html`에 리포트가 남습니다.
