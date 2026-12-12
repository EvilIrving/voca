#!/usr/bin/env bash
# 本地验收闸门：默认编译 debug 变体、跑单元测试并校验 release 源集干净；
# 带 --full 追加 Lint 与 release 凭据检查；带其他参数直接透传给 Gradle。
# 多个子代理同时调用时靠目录锁排队，避免 Gradle 缓存锁互相打架。
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
"$root/tools/repo-hygiene.sh"
cd "$root/android"

if [ -z "${JAVA_HOME:-}" ] && [ -d "/opt/homebrew/opt/openjdk@17" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@17"
fi

lock="$root/android/.gradle/gate.lock"
lock_held=0
release_lock() {
  if [ "$lock_held" -eq 1 ]; then
    rmdir "$lock" 2>/dev/null || true
    lock_held=0
  fi
}
trap release_lock EXIT

mkdir -p "$root/android/.gradle"
for _ in $(seq 1 600); do
  if mkdir "$lock" 2>/dev/null; then
    lock_held=1
    break
  fi
  sleep 2
done
if [ "$lock_held" -ne 1 ]; then
  echo "等待 $lock 超时，请确认没有残留的 Gradle 闸门进程" >&2
  exit 1
fi

mode="custom"
if [ "$#" -eq 0 ]; then
  mode="default"
  set -- :designsystem:compileDebugKotlin :designsystem:testDebugUnitTest :app:compileDebugKotlin :app:testDebugUnitTest
elif [ "$#" -eq 1 ] && [ "$1" = "--full" ]; then
  mode="full"
  set -- :designsystem:compileDebugKotlin :designsystem:testDebugUnitTest :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug
fi

# 本地默认离线构建以提速；CI 环境允许 Gradle 按需拉取未缓存依赖。
gradle_flags=(--console=plain)
if [ -z "${CI:-}" ]; then
  gradle_flags+=(--offline)
fi

./gradlew "$@" "${gradle_flags[@]}"
# 在调用外部检查脚本前主动释锁：secrets-check.sh 会重新进入 gate.sh，持锁调用会死锁。
release_lock

case "$mode" in
  default)
    "$root/tools/check-release-clean.sh"
    ;;
  full)
    "$root/tools/check-release-clean.sh"
    "$root/tools/secrets-check.sh"
    ;;
esac
