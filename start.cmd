@echo off
rem Needs only Docker Desktop. Creates .env on first run, then builds and starts everything in containers.
chcp 65001 >nul
cd /d "%~dp0"
if not defined COMPOSE_PROJECT_NAME set "COMPOSE_PROJECT_NAME=docker"
if not defined COMPOSE_FILE set "COMPOSE_FILE=docker\docker-compose.yml"
if not defined QS_PORT set "QS_PORT=8080"

docker --version >nul 2>&1 || (echo Install Docker Desktop first: https://www.docker.com/products/docker-desktop/ & goto :failed)
docker info >nul 2>&1 && goto :env
echo Starting Docker Desktop...
start "" "%ProgramFiles%\Docker\Docker\Docker Desktop.exe"
for /l %%i in (1,1,60) do (
    ping -n 5 127.0.0.1 >nul
    docker info >nul 2>&1 && goto :env
)
echo Docker Desktop did not start. Start it, then run this again.
goto :failed

:env
if exist .env goto :up
set "TOOL=0"
set "SAMPLE=0"
docker volume inspect %COMPOSE_PROJECT_NAME%_querysentinel_mysql_data >nul 2>&1 && set "TOOL=1"
docker volume inspect %COMPOSE_PROJECT_NAME%_querysentinel_sandbox_mysql_data >nul 2>&1 && set "SAMPLE=1"
docker run --rm -v "%cd%:/repo" -w /repo node:22-alpine node docker/make-env.mjs %TOOL% %SAMPLE% || goto :failed

:up
echo Building and starting. The first run takes several minutes.
docker compose --env-file .env --profile app up -d --build --wait || goto :failed
echo.
echo Ready: http://localhost:%QS_PORT%   ID: admin   Password: QS_PASSWORD in the .env file
echo To stop: docker compose --env-file .env -f docker\docker-compose.yml --profile app down
if not defined QS_NO_BROWSER start "" http://localhost:%QS_PORT%
pause
exit /b 0

:failed
echo.
echo Failed. See the messages above.
pause
exit /b 1
