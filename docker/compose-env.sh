# backup.sh와 restore.sh가 함께 쓴다. COMPOSE_PROJECT_NAME, COMPOSE_FILE, COMPOSE_ENV_FILES를 주면 그것을 따른다.
root=$(cd "$(dirname "$0")/.." && pwd)
export COMPOSE_FILE="${COMPOSE_FILE:-$root/docker/docker-compose.yml}"
# compose 파일이 docker/에 있어, 루트의 .env는 알려 줘야 읽는다
if [ -z "${COMPOSE_ENV_FILES:-}" ] && [ -f "$root/.env" ]; then
	export COMPOSE_ENV_FILES="$root/.env"
fi
