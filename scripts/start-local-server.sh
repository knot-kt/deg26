#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

if [[ -f "${REPO_ROOT}/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "${REPO_ROOT}/.env"
  set +a
fi

PORT="${DEG26_PORT:-8080}"
HEALTH_URL="http://127.0.0.1:${PORT}/health"
LOG_DIR="${REPO_ROOT}/build"
LOG_FILE="${LOG_DIR}/local-server.log"
PID_FILE="${LOG_DIR}/local-server.pid"

if curl -fsS --max-time 2 "${HEALTH_URL}" >/dev/null 2>&1; then
  echo "deg26-server is already healthy at ${HEALTH_URL}; reusing existing instance."
  exit 0
fi

echo "Building :deg26-server:installDist..."
./gradlew :deg26-server:installDist --no-daemon

SERVER_BIN="${REPO_ROOT}/deg26-server/build/install/deg26-server/bin/deg26-server"
if [[ ! -x "${SERVER_BIN}" ]]; then
  echo "Error: Server binary not found at ${SERVER_BIN}" >&2
  exit 1
fi

mkdir -p "${LOG_DIR}"
echo "Starting deg26-server on port ${PORT} (logging to ${LOG_FILE})..."
nohup "${SERVER_BIN}" >"${LOG_FILE}" 2>&1 &
SERVER_PID=$!
echo "${SERVER_PID}" >"${PID_FILE}"

for _ in $(seq 1 30); do
  if curl -fsS --max-time 2 "${HEALTH_URL}" >/dev/null 2>&1; then
    echo "deg26-server is healthy (PID ${SERVER_PID}) at ${HEALTH_URL}."
    exit 0
  fi
  if ! kill -0 "${SERVER_PID}" >/dev/null 2>&1; then
    echo "Error: deg26-server exited prematurely. Tail of ${LOG_FILE}:" >&2
    tail -n 30 "${LOG_FILE}" >&2 || true
    exit 1
  fi
  sleep 1
done

echo "Error: Timed out waiting for ${HEALTH_URL}. Tail of ${LOG_FILE}:" >&2
tail -n 30 "${LOG_FILE}" >&2 || true
exit 1
