// ---- 果汁橙主题：拼在 lib.js 之后、页面脚本之前，只换令牌与构件外观，不碰页面结构 ----
// 原脚本里的描边全是低对比细线，这一层把它们统一成墨色描边加硬投影，做出贴纸质感；
// 页面脚本照旧引用 C.* / F.*，所以令牌在这里原地改写，而不是另起一套名字。
// 组件页已贴着 use_figma 的 5 万字符上限，这里写得尽量紧。
Object.assign(C, {
  paper: '#FFF6E8', tint: '#FFEFD9', hair: '#EADBC4', hairStrong: '#D9C6A8',
  ink: '#1A1714', ink2: '#3A332C', ink3: '#7A6F62', ink4: '#A79A89',
  clay: '#FF5B1F', clayDeep: '#E5450A', clayTint: '#FFE1CF',
  olive: '#12A150', oliveTint: '#DDF5E3', danger: '#E5484D',
  heat0: '#FFEFD9', heat1: '#FFE08A', heat2: '#FFD23F', heat3: '#FF9A3D', heat4: '#FF5B1F'
});
const ff = (family, style) => ({ family, style });
const FG = 'Figtree', CN = 'Noto Sans SC', JB = 'JetBrains Mono';
Object.assign(F, {
  serif: ff(FG, 'Medium'), serifIt: ff(FG, 'Medium Italic'), serifMd: ff(FG, 'SemiBold'),
  serifSb: ff('Bricolage Grotesque', 'Bold'), serifCn: ff(CN, 'Regular'), serifCnMd: ff(CN, 'Medium'),
  sans: ff(FG, 'Regular'), sansMd: ff(FG, 'SemiBold'), sansSb: ff(FG, 'Bold'),
  cn: ff(CN, 'Regular'), cnMd: ff(CN, 'Medium'), mono: ff(JB, 'Regular'), monoMd: ff(JB, 'Medium')
});
const BRAND = ff('Bricolage Grotesque', 'ExtraBold');
for (const f of Object.values(F).concat([BRAND])) await figma.loadFontAsync(f);

// 原稿里出现过的各种暖灰细线，统一认作「描边」。
const HAIRS = [C.hair, C.hairStrong, '#E6E1D2', '#DEE4CF'];
const HARD = { type: 'DROP_SHADOW', color: { ...hx(C.ink), a: 1 }, offset: { x: 0, y: 3 }, radius: 0, spread: 0, blendMode: 'NORMAL', visible: true };
const rr = v => v >= 999 ? v : v <= 6 ? 6 : Math.round(v * 1.22);
function ink(n, fx) { n.strokes = [p(C.ink)]; n.strokeWeight = 1.5; n.strokeAlign = 'INSIDE'; if (fx) n.effects = [HARD]; }

function juice(n, o, name) {
  const r = o.radius || o.rad || 0, k = o.corners;
  if (r) n.cornerRadius = rr(r);
  if (k) { n.topLeftRadius = rr(k[0] || 0); n.topRightRadius = rr(k[1] || 0); n.bottomRightRadius = rr(k[2] || 0); n.bottomLeftRadius = rr(k[3] || 0); }
  const big = Math.max(r, ...(k || [0])) >= 12;
  if (HAIRS.includes(o.stroke)) ink(n, big && [C.card, C.tint, C.oliveTint].includes(o.fill));
  // 陶土实底的大按钮换成橙色贴纸；半透明的录音光晕不算按钮。
  if (o.fill === C.clay && o.fillA === undefined && r >= 999 && (o.h || 0) >= 32) ink(n, 1);
  if (name === 'Speaker/Bubble/User') {
    n.fills = [p(C.clay)]; ink(n, 1);
    n.findAll(x => x.type === 'TEXT').forEach(x => { x.fills = [p('#FFFFFF')]; });
  }
  if (name && name.indexOf('Speaker/Score/Badge') === 0) ink(n);
}
function frame(a, b, o) { const f = frame0(a, b, o); juice(f, o, b); return f; }
function comp(a, b, o, d) { const c = comp0(a, b, o, d); juice(c, o, b); return c; }
// 品牌字样是全稿唯一保留个性字体的地方。
function t(a, s, o) { const n = t0(a, s, o); if (s === 'Voca' && o && o.size >= 24) n.fontName = BRAND; return n; }
