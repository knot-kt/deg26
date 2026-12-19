#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
PKG="dev.knotkt.deg26"
ACTIVITY="${PKG}/dev.knotkt.deg26.android.MainActivity"
TIMESTAMP="$(date +%Y%m%d-%H%M%S)"
OUT_DIR="${1:-${REPO_ROOT}/build/perf/${TIMESTAMP}}"

if ! command -v adb >/dev/null 2>&1; then
  echo "Error: adb not found in PATH." >&2
  exit 1
fi

DEVICE_COUNT="$(adb devices | awk 'NR>1 && $2=="device" {count++} END {print count+0}')"
if [[ "${DEVICE_COUNT}" -eq 0 ]]; then
  echo "Error: No connected Android device or emulator detected via adb." >&2
  exit 1
fi

mkdir -p "${OUT_DIR}"
echo "Collecting performance metrics for ${PKG} into ${OUT_DIR}..."

# Reset gfxinfo stats before cold start
adb shell dumpsys gfxinfo "${PKG}" reset >/dev/null 2>&1 || true

echo "==> Cold start: am start -W -S ${ACTIVITY}"
adb shell am start -W -S "${ACTIVITY}" | tee "${OUT_DIR}/cold-start.txt"

# Allow initial frames and background sync to settle
sleep 3

echo "==> Memory snapshot: dumpsys meminfo ${PKG}"
adb shell dumpsys meminfo "${PKG}" >"${OUT_DIR}/meminfo.txt"
grep -E "TOTAL PSS:|TOTAL:" "${OUT_DIR}/meminfo.txt" || true

echo "==> Steady-state frame stats: dumpsys gfxinfo ${PKG} framestats"
adb shell dumpsys gfxinfo "${PKG}" framestats >"${OUT_DIR}/gfxinfo-framestats.txt"
grep -E "Total frames rendered:|Janky frames:|50th percentile:|90th percentile:|95th percentile:|99th percentile:" "${OUT_DIR}/gfxinfo-framestats.txt" || true

echo "Performance capture complete: ${OUT_DIR}"
