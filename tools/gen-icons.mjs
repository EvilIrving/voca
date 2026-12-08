// 从 tools/figma/fluent-compact.js 与 tools/figma/fluent-night.json 合并生成 Compose 图标源码。
// 用法：node tools/gen-icons.mjs
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const src = readFileSync(resolve(root, "tools/figma/fluent-compact.js"), "utf8");
const json = src.slice(src.indexOf("{"), src.lastIndexOf("}") + 1);
const legacyTable = JSON.parse(json);
const nightTable = JSON.parse(readFileSync(resolve(root, "tools/figma/fluent-night.json"), "utf8"));

const pathOf = (svg) => {
  const m = svg.match(/d="([^"]+)"/);
  if (!m) throw new Error("no path in " + svg);
  return m[1];
};

const esc = (s) => s.replace(/\\/g, "\\\\").replace(/"/g, '\\"');

const merged = new Map();
for (const [name, v] of Object.entries(legacyTable)) {
  const [vw, vh] = v.vb.split(" ").slice(2).map(Number);
  merged.set(name, { name, vw, vh, d: pathOf(v.d) });
}
for (const [name, d] of Object.entries(nightTable)) {
  // 夜光图标统一 24x24 视口，同名图标以夜光画板为准，保留旧名兼容未迁完的调用方。
  merged.set(name, { name, vw: 24, vh: 24, d });
}
const entries = Array.from(merged.values());

const kotlinName = (n) => n[0].toUpperCase() + n.slice(1);

const body = entries
  .map(
    (e) => `    val ${kotlinName(e.name)}: ImageVector by lazy {
        vector("${e.name}", ${e.vw}f, ${e.vh}f, "${esc(e.d)}")
    }`,
  )
  .join("\n\n");

const out = `package com.voca.speaker.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// 由 tools/gen-icons.mjs 从微软 Fluent System Icons 的真实路径生成，改动请回到脚本。
object FluentIcons {
    private val cache = HashMap<String, ImageVector>()

    private fun vector(name: String, width: Float, height: Float, path: String): ImageVector =
        cache.getOrPut(name) {
            ImageVector.Builder(
                name = name,
                defaultWidth = width.dp,
                defaultHeight = height.dp,
                viewportWidth = width,
                viewportHeight = height,
            ).apply {
                addPath(
                    pathData = PathParser().parsePathString(path).toNodes(),
                    fill = SolidColor(Color.Black),
                )
            }.build()
        }

${body}
}
`;

const target = resolve(root, "android/app/src/main/java/com/voca/speaker/ui/icon/FluentIcons.kt");
mkdirSync(dirname(target), { recursive: true });
writeFileSync(target, out);
console.log(`wrote ${target} with ${entries.length} icons`);
