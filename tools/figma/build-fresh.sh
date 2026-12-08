#!/bin/bash
# 用法：./build-fresh.sh <components|org|screens|drawer|tokens> "说明"
# 同一批页面脚本套上 theme-fresh.js，产出到「焕新」系列页面，原页面不动。
set -e
name=$1
desc=${2:-重建焕新画板}
dir=$(cd "$(dirname "$0")" && pwd)
out="/tmp/figma-fresh-$name.js"
{
  # 主题层多出的几 KB 会把组件页顶出 5 万字符上限，图标表只留页面脚本里用得到的那些。
  python3 - "$dir/fluent-compact.js" "$dir/$name.js" <<'PY'
import json, sys
src = open(sys.argv[1]).read().strip()
body = src[src.index('{'):src.rindex('}') + 1]
table = json.loads(body)
script = open(sys.argv[2]).read()
keep = {k: v for k, v in table.items() if "'" + k + "'" in script or '"' + k + '"' in script}
print('const FLUENT=' + json.dumps(keep, ensure_ascii=False, separators=(',', ':')) + ';')
PY
  sed -e 's/^function frame(/function frame0(/' -e 's/^function comp(/function comp0(/' -e 's/^function t(/function t0(/' "$dir/lib.js"
  cat "$dir/theme-fresh.js"
  sed -e "s/'00 · 规范'/'14 · 规范 · 焕新'/g" \
      -e "s/'01 · 组件'/'11 · 组件 · 焕新'/g" \
      -e "s/'02 · 界面'/'12 · 界面 · 焕新'/g" \
      -e "s/'侧边抽屉交互原型'/'13 · 抽屉 · 焕新'/g" "$dir/$name.js"
} | python3 "$dir/minify.py" > "$out"
wc -c "$out"
[ -n "$DRY" ] && exit 0
cd /Users/actor/Documents/code/swift-daily-oracle/tools/figma-mcp
python3 run.py "$out" --file 6br1NEidzHTn39lmijberV --desc "$desc"
