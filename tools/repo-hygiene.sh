#!/usr/bin/env bash
# 只许留在本机的东西不能顺便跟着推送走：竞品取证材料、真机序列号。进了索引就报错。
# 用法：tools/repo-hygiene.sh
set -uo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root" || exit 2

failed=0
fail() { printf 'FAIL  %s\n' "$*"; failed=1; }
pass() { printf 'ok    %s\n' "$*"; }

for path in hiecho-reverse PROJECT_MEMORY.md docs/design/competitor-icons; do
  count=$(git ls-files -- "$path" | wc -l | tr -d ' ')
  if [ "$count" -gt 0 ]; then
    fail "$path 有 $count 个文件在索引里：git rm -r --cached $path"
  else
    pass "$path 不在索引里"
  fi
done

serial="${VOCA_DEV:-${QOD_DEV:-}}"
if [ -z "$serial" ]; then
  pass "没给 VOCA_DEV，序列号这一项跳过"
else
  hits=$(git grep -I -l -F "$serial" -- . 2>/dev/null || true)
  if [ -n "$hits" ]; then
    fail "仓库里带着设备序列号：$(printf '%s ' $hits)"
  else
    pass "序列号没进版本库"
  fi
fi

for needle in "6br1NEidzHTn39lmijberV" "voca-server" "docs/design/product.md"; do
  if grep -qF "$needle" AGENTS.md 2>/dev/null; then
    pass "AGENTS.md 含关键资产索引 $needle"
  else
    fail "AGENTS.md 缺少关键资产索引：$needle"
  fi
done

stale_hits=$(grep -rnE "半屏白卡|羊皮纸基底|羊皮纸底色|低饱和羊皮纸|build-night\.sh|night-spec\.js" AGENTS.md README.md docs/design/product.md docs/design/concept.md 2>/dev/null || true)
if [ -n "$stale_hits" ]; then
  fail "文档中残留已废弃的旧界面或旧建稿脚本描述：$stale_hits"
else
  pass "核心文档无过期界面与旧建稿脚本残留"
fi

# 设计系统边界守门：:app 主源集不得绕开 :designsystem 直接写色值、圆角、旧 Palette 或 Night 前缀组件。
ds_violations=$(grep -rnE "Color\(0x|RoundedCornerShape\(|\bPalette\.|MaterialTheme\.colorScheme|\bNight[A-Z]" android/app/src/main/java 2>/dev/null || true)
if [ -n "$ds_violations" ]; then
  fail ":app 主源集违反设计系统隔离约束（请改用 :designsystem 令牌与 Voca* 组件）："$'\n'"$ds_violations"
else
  pass ":app 主源集无色值字面量、圆角字面量、Palette 或 Night 前缀残留"
fi

exit "$failed"
