#!/usr/bin/env bash
# 串行调度 pi 手机采样工作者：目录锁互斥 + 独立进程组超时清理，防止多路争抢同一台设备。
set -euo pipefail

MODEL="opencode-go/deepseek-v4.1-flash"
TIMEOUT_SEC=1200
LOG_DIR="/tmp/pi-workers"
LOCK="/tmp/phone_research.lock"

usage() {
  echo "Usage: $(basename "$0") [--model MODEL] [--timeout SEC] [--log-dir DIR] <brief.md> [brief2.md ...]" >&2
  exit 1
}

BRIEFS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --model) MODEL="$2"; shift 2 ;;
    --timeout) TIMEOUT_SEC="$2"; shift 2 ;;
    --log-dir) LOG_DIR="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) BRIEFS+=("$1"); shift ;;
  esac
done
[[ ${#BRIEFS[@]} -gt 0 ]] || usage

if ! mkdir "$LOCK" 2>/dev/null; then
  echo "LOCKED: phone worker already active (pid=$(cat "$LOCK/pid" 2>/dev/null || echo unknown))" >&2
  exit 2
fi
cleanup() {
  rm -f "$LOCK/pid"
  rmdir "$LOCK" 2>/dev/null || true
}
trap cleanup EXIT
echo $$ > "$LOCK/pid"

mkdir -p "$LOG_DIR"

for BRIEF in "${BRIEFS[@]}"; do
  if [[ ! -f "$BRIEF" ]]; then
    echo "Missing brief: $BRIEF" >&2
    exit 1
  fi
  NAME="$(basename "$BRIEF" .md)"
  LOG="$LOG_DIR/${NAME}-$(date '+%Y%m%d-%H%M%S').log"
  echo "[$(date '+%H:%M:%S')] START brief=$BRIEF model=$MODEL timeout=${TIMEOUT_SEC}s log=$LOG" | tee "$LOG"

  python3 - "$TIMEOUT_SEC" "$MODEL" "$BRIEF" "$LOG" <<'PY'
import os, signal, subprocess, sys, time
timeout, model, brief_path, log_path = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
brief = open(brief_path, encoding="utf-8").read()
with open(log_path, "a", encoding="utf-8") as lf:
    p = subprocess.Popen(
        ["pi", "--model", model, "--no-session", "-p", brief],
        stdout=lf, stderr=subprocess.STDOUT, start_new_session=True,
    )
    try:
        rc = p.wait(timeout=timeout)
        lf.write(f"\n[{time.strftime('%H:%M:%S')}] PI_EXITED rc={rc}\n")
    except subprocess.TimeoutExpired:
        lf.write(f"\n[{time.strftime('%H:%M:%S')}] TIMEOUT after {timeout}s, terminating pgid {p.pid}\n")
        try:
            os.killpg(p.pid, signal.SIGTERM)
            time.sleep(2)
            if p.poll() is None:
                os.killpg(p.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
PY

  echo "[$(date '+%H:%M:%S')] DONE brief=$BRIEF" | tee -a "$LOG"
done
