#!/bin/bash
# 用法：./build-night.sh <night-脚本名> "说明"
# 夜光整套与旧画板零共享：只拼 night-lib.js 与按需裁剪的图标表，产出到「夜光」系列页面。
set -e
name=$1
desc=${2:-夜光画板}
dir=$(cd "$(dirname "$0")" && pwd)
out="/tmp/figma-$name.js"
{
  python3 - "$dir/fluent-night.json" "$dir/$name.js" <<'PY'
import json, sys, re
table = json.load(open(sys.argv[1]))
script = open(sys.argv[2]).read() + open(sys.argv[1].replace('fluent-night.json', 'night-lib.js')).read()
keep = table if "@icons" in script else {}
print('const ICONS=' + json.dumps(keep, separators=(',', ':')) + ';')
PY
  cat "$dir/night-lib.js" "$dir/$name.js"
} | python3 "$dir/minify.py" > "$out"
wc -c "$out"
[ -n "$DRY" ] && exit 0
cd /Users/actor/Documents/code/swift-daily-oracle/tools/figma-mcp
python3 run.py "$out" --file 6br1NEidzHTn39lmijberV --desc "$desc"
