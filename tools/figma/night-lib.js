// ---- 夜光：独立于 lib.js 的一套画板基座，build-night.sh 把它拼在每张页面脚本之前 ----
// 按钮的图标层默认隐藏，实例里要能找得到它才能按需显示
figma.skipInvisibleInstanceChildren = false;
// 颜色按身份分工：青柠只属于「你」（你的声音、你的动作、你掌握的东西），
// 紫光只属于陪练，粉色只给发音，薰衣草只给语法。界面不用文字解释谁是谁，靠颜色就能认出。
const C = {
  bg: '#0F0F14', s1: '#1D1C25', s2: '#26252F', s3: '#34323F', line: '#2E2C3A',
  tx: '#F4F3F8', t2: '#C5C3D0', t3: '#8C8A99', t4: '#5E5C6B',
  lime: '#C8FF2E', pink: '#FF6FB5', lav: '#C9B8FF', vio: '#7C5CFF', red: '#FF5A5F', amber: '#FFC94D'
};
const ff = (family, style) => ({ family, style });
const FONTS = [
  ['Inter', 'Regular'], ['Inter', 'Medium'], ['Inter', 'Semi Bold'], ['Inter', 'Bold'], ['Inter', 'Extra Bold'],
  ['Newsreader', 'Regular'], ['Newsreader', 'Medium'], ['Newsreader', 'SemiBold'], ['Newsreader', 'Bold'], ['Newsreader', 'Italic'], ['Newsreader', 'Bold Italic'],
  ['Noto Serif SC', 'Regular'], ['Noto Serif SC', 'Medium'], ['Noto Serif SC', 'SemiBold'], ['Noto Serif SC', 'Bold'],
  ['Noto Sans SC', 'Regular'], ['Noto Sans SC', 'Medium'], ['Noto Sans SC', 'Bold'],
  ['IBM Plex Mono', 'Regular'], ['IBM Plex Mono', 'Medium'], ['IBM Plex Mono', 'SemiBold'], ['IBM Plex Mono', 'Bold']
];
for (const [a, b] of FONTS) await figma.loadFontAsync(ff(a, b));
const CJK = /[\u3000-\u9fff\uff00-\uffef]/;
const W = { r: ['Regular', 'Regular'], m: ['Medium', 'Medium'], s: ['Semi Bold', 'Medium'], b: ['Bold', 'Bold'], x: ['Extra Bold', 'Bold'] };
const WS = { r: ['Regular', 'Regular'], m: ['Medium', 'Medium'], s: ['SemiBold', 'SemiBold'], b: ['Bold', 'Bold'], x: ['Bold', 'Bold'], it: ['Italic', 'Regular'], bi: ['Bold Italic', 'Bold'] };
// 规范页建的「Night」变量集合是颜色的唯一来源：凡是令牌色都绑到变量上，改一处整套跟着变。
const VAR = {};
{
  const cs = await figma.variables.getLocalVariableCollectionsAsync();
  const col = cs.find(c => c.name === 'Night');
  if (col) for (const id of col.variableIds) {
    const v = await figma.variables.getVariableByIdAsync(id);
    const val = v.valuesByMode[col.modes[0].modeId];
    if (val && val.r !== undefined) VAR['#' + [val.r, val.g, val.b].map(x => Math.round(x * 255).toString(16).padStart(2, '0')).join('').toUpperCase()] = v;
  }
}
function p(hex, a) {
  const paint = { type: 'SOLID', color: hx(hex), opacity: a === undefined ? 1 : a };
  const v = VAR[hex.toUpperCase()];
  // 绑了变量的 paint 落到节点上透明度会被重置成 1，所以半透明的浅底只记色值不绑定
  return v && paint.opacity === 1 ? figma.variables.setBoundVariableForPaint(paint, 'color', v) : paint;
}
// 组件页的主组件按「组件集/变体」索引，界面脚本只摆实例、改文字、换图标。
const COMP = {};
async function loadComps() {
  const pg = figma.root.children.find(x => x.name === '21 · 夜光 · 组件');
  if (!pg) return;
  await pg.loadAsync();
  for (const c of pg.findAllWithCriteria({ types: ['COMPONENT'] })) COMP[c.parent.type === 'COMPONENT_SET' ? c.parent.name + '/' + c.name : c.name] = c;
}
await loadComps();
// 实例里的中英互换时，正文保留 Inter ↔ 思源黑体，标题保留 Newsreader ↔ 思源宋体
const CNW = { Regular: 'Regular', Medium: 'Medium', 'Semi Bold': 'Medium', SemiBold: 'Medium', Bold: 'Bold', 'Extra Bold': 'Bold' };
const CNSW = { Regular: 'Regular', Medium: 'Medium', SemiBold: 'SemiBold', Bold: 'Bold', Italic: 'Regular', 'Bold Italic': 'Bold' };
function setT(n, s, hl) {
  const f = n.fontName;
  if (f !== figma.mixed) {
    if (CJK.test(s) && f.family === 'Inter') n.fontName = ff('Noto Sans SC', CNW[f.style] || 'Medium');
    else if (!CJK.test(s) && f.family === 'Noto Sans SC') n.fontName = ff('Inter', f.style === 'Regular' ? 'Regular' : f.style === 'Bold' ? 'Bold' : 'Medium');
    else if (CJK.test(s) && f.family === 'Newsreader') n.fontName = ff('Noto Serif SC', CNSW[f.style] || 'SemiBold');
    else if (!CJK.test(s) && f.family === 'Noto Serif SC') n.fontName = ff('Newsreader', f.style === 'Regular' ? 'Regular' : f.style === 'Bold' ? 'Bold' : 'SemiBold');
  }
  n.characters = s;
  paintHl(n, s, hl);
}
function paintHl(n, s, hl) {
  for (const h of hl || []) {
    const i = s.indexOf(h[0]); if (i < 0) continue;
    const j = i + h[0].length;
    n.setRangeFills(i, j, [p(h[1])]);
    if (h[2]) {
      const serif = h[2] === 'it' || h[2] === 'bi';
      const tbl = serif ? WS : W;
      const fam = serif ? (CJK.test(h[0]) ? 'Noto Serif SC' : 'Newsreader') : (CJK.test(h[0]) ? 'Noto Sans SC' : 'Inter');
      n.setRangeFontName(i, j, ff(fam, tbl[h[2]][CJK.test(h[0]) ? 1 : 0]));
    }
    if (h[3]) n.setRangeTextDecoration(i, j, 'UNDERLINE');
  }
}
function recolor(n, c) { for (const v of n.findAll(x => x.type === 'VECTOR' || x.type === 'BOOLEAN_OPERATION')) v.fills = [p(c)]; }
// U(父, '组件集/变体', { t: {文字层: 文本 | [文本, 高亮]}, ic: {图标层: [图标名, 颜色]}, hide: [层名], w:'fill', x, y })
function U(par, key, o) {
  o = o || {};
  const c = COMP[key];
  if (!c) throw new Error('缺组件 ' + key);
  const i = c.createInstance();
  par.appendChild(i);
  for (const [k, v] of Object.entries(o.t || {})) {
    const n = i.findOne(x => x.type === 'TEXT' && x.name === k);
    if (!n) throw new Error(key + ' 没有文字层 ' + k);
    const [s, hl] = Array.isArray(v) ? v : [v];
    setT(n, s, hl);
  }
  for (const [k, v] of Object.entries(o.ic || {})) {
    const n = i.findOne(x => x.type === 'INSTANCE' && x.name === k);
    if (!n) throw new Error(key + ' 没有图标层 ' + k);
    const [nm, col] = [].concat(v);
    if (nm) n.swapComponent(COMP['Icon/' + nm]);
    if (col) recolor(n, col);
  }
  for (const [k, v] of Object.entries(o.swap || {})) { const n = i.findOne(x => x.type === 'INSTANCE' && x.name === k); if (n) n.swapComponent(COMP[v]); }
  for (const [k, v] of Object.entries(o.fill || {})) { const n = i.findOne(x => x.name === k); if (n) n.fills = v ? [p(v[0], v[1])] : []; }
  for (const [k, v] of Object.entries(o.size || {})) { const n = i.findOne(x => x.name === k); if (n) n.resize(v[0], v[1]); }
  for (const [k, v] of Object.entries(o.arc || {})) { const n = i.findOne(x => x.name === k); if (n) n.arcData = { startingAngle: -Math.PI / 2, endingAngle: -Math.PI / 2 + Math.PI * 2 * v, innerRadius: n.arcData.innerRadius }; }
  for (const k of o.hide || []) { const n = i.findOne(x => x.name === k); if (n) n.visible = false; }
  for (const k of o.show || []) { const n = i.findOne(x => x.name === k); if (n) n.visible = true; }
  if (o.w === 'fill') i.layoutSizingHorizontal = 'FILL';
  if (o.grow) i.layoutGrow = 1;
  if (o.x !== undefined) at(i, o.x, o.y);
  return i;
}
function hx(h) { h = h.replace('#', ''); return { r: parseInt(h.slice(0, 2), 16) / 255, g: parseInt(h.slice(2, 4), 16) / 255, b: parseInt(h.slice(4, 6), 16) / 255 }; }
const sh = (c, a, r, y, s) => ({ type: 'DROP_SHADOW', color: { ...hx(c), a }, offset: { x: 0, y: y || 0 }, radius: r, spread: s || 0, blendMode: 'NORMAL', visible: true });
const inAL = n => n.parent && n.parent.layoutMode && n.parent.layoutMode !== 'NONE';
function at(n, x, y) { if (inAL(n)) n.layoutPositioning = 'ABSOLUTE'; n.x = x; n.y = y; return n; }

function box(par, o) {
  o = o || {};
  const f = figma.createFrame();
  par.appendChild(f);
  f.name = o.n || 'box';
  f.fills = o.fill ? [p(o.fill, o.fa)] : (o.grad ? [o.grad] : []);
  f.clipsContent = !!o.clip;
  if (o.stroke) { f.strokes = [p(o.stroke, o.sa)]; f.strokeWeight = o.sw || 1; f.strokeAlign = 'INSIDE'; if (o.dash) f.dashPattern = o.dash; }
  if (o.dir) {
    f.layoutMode = o.dir === 'V' ? 'VERTICAL' : 'HORIZONTAL';
    f.itemSpacing = o.gap || 0;
    const d = [].concat(o.pad === undefined ? 0 : o.pad);
    const q = d.length === 1 ? [d[0], d[0], d[0], d[0]] : d.length === 2 ? [d[0], d[1], d[0], d[1]] : d;
    [f.paddingTop, f.paddingRight, f.paddingBottom, f.paddingLeft] = q;
    f.primaryAxisAlignItems = o.main || 'MIN';
    f.counterAxisAlignItems = o.cross || 'MIN';
    if (o.wrap) { f.layoutWrap = 'WRAP'; f.counterAxisSpacing = o.wrap; }
  }
  const nw = typeof o.w === 'number', nh = typeof o.h === 'number';
  if (nw || nh || !o.dir) f.resize(nw ? o.w : 100, nh ? o.h : 100);
  if (o.dir) { if (!nw) f.layoutSizingHorizontal = 'HUG'; if (!nh) f.layoutSizingVertical = 'HUG'; }
  if (o.w === 'fill') f.layoutSizingHorizontal = 'FILL';
  if (o.h === 'fill') f.layoutSizingVertical = 'FILL';
  if (o.r !== undefined) f.cornerRadius = o.r;
  if (o.rs) [f.topLeftRadius, f.topRightRadius, f.bottomRightRadius, f.bottomLeftRadius] = o.rs;
  if (o.x !== undefined) at(f, o.x, o.y);
  const fx = [];
  if (o.glow) fx.push(sh(o.glow[0], o.glow[1], o.glow[2] || 24, o.glow[3] || 0));
  if (o.shadow) fx.push(sh('#000000', o.shadow, 32, 12));
  if (o.bgblur) fx.push({ type: 'BACKGROUND_BLUR', radius: o.bgblur, visible: true });
  f.effects = fx;
  if (o.op !== undefined) f.opacity = o.op;
  if (o.grow) f.layoutGrow = 1;
  return f;
}
// 三层字体：展示与标题用 Newsreader + 思源宋体（o.serif），正文与界面用 Inter + 思源黑体，计时与编号用 IBM Plex Mono（o.mono）。
function tx(par, s, o) {
  o = o || {};
  const n = figma.createText();
  par.appendChild(n);
  const cj = CJK.test(s);
  if (o.mono) {
    n.fontName = ff('IBM Plex Mono', o.w === 'b' || o.w === 'x' ? 'Bold' : o.w === 's' ? 'SemiBold' : o.w === 'm' ? 'Medium' : 'Regular');
  } else if (o.serif) {
    const sw = WS[o.w || 'b'];
    n.fontName = ff(cj ? 'Noto Serif SC' : 'Newsreader', sw[cj ? 1 : 0]);
  } else {
    const w = W[o.w || 'm'];
    n.fontName = ff(cj ? 'Noto Sans SC' : 'Inter', w[cj ? 1 : 0]);
  }
  n.fontSize = o.s || 14;
  n.lineHeight = { unit: 'PIXELS', value: o.lh || Math.round((o.s || 14) * 1.42) };
  if (o.ls) n.letterSpacing = { unit: 'PERCENT', value: o.ls };
  n.fills = [p(o.c || C.tx, o.a)];
  n.textAlignHorizontal = o.al || 'LEFT';
  n.characters = s;
  n.textAutoResize = 'WIDTH_AND_HEIGHT';
  if (o.wd === 'fill') { n.textAutoResize = 'HEIGHT'; n.layoutSizingHorizontal = 'FILL'; }
  else if (o.wd) { n.textAutoResize = 'HEIGHT'; n.resize(o.wd, n.height); }
  paintHl(n, s, o.hl);
  if (o.x !== undefined) at(n, o.x, o.y);
  n.name = o.n || s.slice(0, 18);
  return n;
}
// 有图标组件就摆实例（可整体换色、可在实例上换图标），只有建图标组件那一步才直接吃 SVG 路径
function ic(par, name, size, color, o) {
  let n;
  if (COMP['Icon/' + name]) {
    n = COMP['Icon/' + name].createInstance();
    par.appendChild(n);
    n.resize(size, size);
    recolor(n, color);
  } else {
    const d = typeof ICONS !== 'undefined' && ICONS[name];
    if (!d) throw new Error('icon ' + name);
    n = figma.createNodeFromSvg('<svg xmlns="http://www.w3.org/2000/svg" width="' + size + '" height="' + size + '" viewBox="0 0 24 24"><path d="' + d + '" fill="' + color + '"/></svg>');
    par.appendChild(n);
  }
  n.name = 'icon';
  if (o && o.x !== undefined) at(n, o.x, o.y);
  return n;
}
function blob(par, x, y, d, c, a, blur) {
  const e = figma.createEllipse();
  par.appendChild(e);
  e.resize(d, d); at(e, x, y);
  e.fills = [p(c, a)];
  e.effects = [{ type: 'LAYER_BLUR', radius: blur || 90, visible: true }];
  e.name = 'glow';
  return e;
}
function dot(par, d, c, o) { const e = figma.createEllipse(); par.appendChild(e); e.resize(d, d); e.fills = [p(c, o && o.a)]; if (o && o.x !== undefined) at(e, o.x, o.y); if (o && o.glow) e.effects = [sh(c, o.glow, d * 1.6)]; e.name = 'dot'; return e; }
function ring(par, d, c, w, o) { const e = figma.createEllipse(); par.appendChild(e); e.resize(d, d); e.fills = []; e.strokes = [p(c, o && o.a)]; e.strokeWeight = w; // 弧线用填充的圆环画，描边加 arcData 会连出两条半径
  if (o && o.arc !== undefined) { e.strokes = []; e.fills = [p(c, o.a)]; e.arcData = { startingAngle: -Math.PI / 2, endingAngle: -Math.PI / 2 + Math.PI * 2 * o.arc, innerRadius: 1 - 2 * w / d }; } if (o && o.x !== undefined) at(e, o.x, o.y); e.name = 'ring'; return e; }
// 圆形图标钮
function ib(par, name, o) {
  o = o || {};
  const s = o.s || 40;
  const f = box(par, { n: 'btn/' + name, dir: 'H', w: s, h: s, r: s / 2, main: 'CENTER', cross: 'CENTER', fill: o.fill, fa: o.fa, stroke: o.stroke, sa: o.sa, glow: o.glow, x: o.x, y: o.y });
  ic(f, name, o.is || Math.round(s * 0.5), o.c || C.tx);
  return f;
}
// 胶囊：芯片、标签、按钮都用它，h 决定分量
function pill(par, label, o) {
  o = o || {};
  const h = o.h || 28;
  const f = box(par, { n: 'pill/' + label, dir: 'H', h, pad: [0, o.px || Math.round(h * 0.45)], gap: o.gap || 6, r: h / 2, main: 'CENTER', cross: 'CENTER', fill: o.fill, fa: o.fa, stroke: o.stroke, sa: o.sa, glow: o.glow, w: o.w, x: o.x, y: o.y });
  if (o.icon) ic(f, o.icon, o.is || Math.round(h * 0.5), o.ic || o.c || C.tx);
  if (label) tx(f, label, { s: o.ts || Math.round(h * 0.44), w: o.tw || 's', c: o.c || C.tx, n: o.tn || 'label' });
  if (o.ricon) ic(f, o.ricon, o.is || Math.round(h * 0.5), o.ic || o.c || C.tx);
  return f;
}
// 手机画框：深底、左上紫光、右下青柠光，360×792 与旧栅格一致
function phone(page, name, x, y, o) {
  o = o || {};
  const f = box(page, { n: name, fill: C.bg, w: 360, h: 792, r: 36, clip: true });
  f.x = x; f.y = y;
  if (o.glow !== false) { blob(f, -130, -150, 330, o.g1 || C.vio, o.a1 === undefined ? 0.38 : o.a1); blob(f, 190, 600, 300, o.g2 || C.lime, o.a2 === undefined ? 0.13 : o.a2); }
  if (COMP.StatusBar) U(f, 'StatusBar', { x: 0, y: 0 });
  else { tx(f, '9:41', { s: 14, w: 's', x: 26, y: 13 }); }
  return f;
}
// 顶栏：左钮、标题、右侧若干钮，贴在状态栏下方 44
function top(ph, o) {
  const f = box(ph, { n: 'topbar', dir: 'H', w: 360, h: 52, pad: [0, 14], gap: 8, cross: 'CENTER', x: 0, y: 40 });
  if (o.l) ib(f, o.l, { s: 40, is: 22 });
  const mid = box(f, { dir: 'V', gap: 0, grow: 1, w: 'fill' });
  if (o.title) tx(mid, o.title, { s: o.ts || 20, w: 'b' });
  if (o.sub) tx(mid, o.sub, { s: 11, w: 'm', c: C.t3 });
  for (const r of o.r || []) typeof r === 'string' ? ib(f, r, { s: 40, is: 22 }) : r(f);
  return f;
}
function badge(par, n, o) { const b = box(par, { dir: 'H', h: 18, pad: [0, 5], r: 9, main: 'CENTER', cross: 'CENTER', fill: o && o.fill || C.pink, x: o && o.x, y: o && o.y }); b.minWidth = 18; tx(b, String(n), { s: 11, w: 'b', c: C.bg }); return b; }
function card(par, o) { o = o || {}; return box(par, Object.assign({ dir: 'V', gap: 10, pad: 16, r: 24, fill: C.s1, w: 'fill' }, o)); }
function hr(par, o) { const f = box(par, { w: 10, h: 1, fill: C.tx, fa: 0.08 }); f.layoutSizingHorizontal = 'FILL'; return f; }
// 波形：给一组 0..1 的高度，按色画竖条
function wave(par, hs, o) {
  o = o || {};
  const f = box(par, { n: 'wave', dir: 'H', gap: o.gap || 3, cross: 'CENTER', h: o.h || 40, x: o.x, y: o.y });
  hs.forEach((v, i) => box(f, { w: o.bw || 3, h: Math.max(3, Math.round(v * (o.h || 40))), r: 2, fill: (o.cut !== undefined && i >= o.cut) ? (o.c2 || C.t4) : (o.c || C.lime) }));
  return f;
}
const WV = n => Array.from({ length: n }, (_, i) => 0.25 + 0.75 * Math.abs(Math.sin(i * 0.9) * Math.cos(i * 0.37 + 1)));
// 语音坞：左键盘、中央青柠圆钮、右语块牌堆，整套产品唯一的说话入口
function dock(ph, o) {
  o = o || {};
  const bar = box(ph, { n: 'dock', dir: 'H', w: 328, h: 68, r: 34, pad: [0, 14], main: 'SPACE_BETWEEN', cross: 'CENTER', fill: C.s1, fa: 0.92, stroke: C.tx, sa: 0.06, bgblur: 20, x: 16, y: 706 });
  ib(bar, 'keyboard', { s: 44, is: 22, c: C.t2 });
  const r = box(bar, { dir: 'H', w: 44, h: 44 });
  ib(r, 'layer', { s: 44, is: 22, c: C.t2, x: 0, y: 0 });
  if (o.badge) badge(r, o.badge, { x: 26, y: -2 });
  const orb = box(ph, { n: 'orb', dir: 'H', w: 76, h: 76, r: 38, main: 'CENTER', cross: 'CENTER', fill: C.lime, glow: [C.lime, 0.55, 27], x: 142, y: 690 });
  ic(orb, 'mic', 32, C.bg);
  if (o.hint) pill(ph, o.hint, { h: 30, fill: C.s2, c: C.t2, ts: 12, x: 0, y: 646 }).x = 180 - 40;
  return { bar, orb };
}
function cap(page, s, x, y, sub) { tx(page, s, { s: 22, w: 'b', c: C.tx, x, y }); if (sub) tx(page, sub, { s: 13, w: 'r', c: C.t3, x, y: y + 32, wd: 360 }); }
function stage(name) { const pg = figma.root.children.find(p => p.name === name) || (() => { const n = figma.createPage(); n.name = name; return n; })(); return pg; }
function wipe(pg, prefix) { for (const n of pg.children.slice()) if (n.name.startsWith(prefix)) n.remove(); }
// 每排画板前放一块深色底板，整页读起来像一张夜景
function row(pg, key, title, sub, y, n) {
  wipe(pg, key);
  const bd = box(pg, { n: key + ' 底板', w: 120 + n * 400, h: 1050, r: 48, fill: '#08080B' });
  bd.x = 0; bd.y = y;
  tx(bd, key, { s: 14, w: 'b', c: C.lime, x: 60, y: 44, ls: 12 });
  tx(bd, title, { s: 34, w: 'b', serif: 1, x: 60, y: 66 });
  if (sub) tx(bd, sub, { s: 14, w: 'r', c: C.t3, x: 60, y: 116, wd: 120 + n * 400 - 120 });
  return bd;
}
function slot(bd, i, label, o) { tx(bd, label, { s: 15, w: 's', c: C.t2, x: 60 + i * 400, y: 160 }); return phone(bd, label, 60 + i * 400, 196, o); }
// 系统键盘只画个轮廓，交代输入法弹起后的占位
function kb(ph, num) {
  const k = box(ph, { n: 'keyboard', dir: 'V', w: 360, h: num ? 240 : 270, pad: [10, 6], gap: 10, fill: '#1A1922', x: 0, y: num ? 552 : 522 });
  const rows = num ? [['1', '2', '3'], ['4', '5', '6'], ['7', '8', '9'], ['', '0', '⌫']] : ['qwertyuiop', 'asdfghjkl', 'zxcvbnm', ['123', ' ', '↵']];
  for (const r of rows) {
    const rr = box(k, { dir: 'H', gap: 6, w: 'fill', main: 'CENTER' });
    for (const ch of (typeof r === 'string' ? r.split('') : r)) {
      const wd = num ? 110 : ch === ' ' ? 200 : ch.length > 1 ? 60 : 30;
      const kk = box(rr, { dir: 'H', w: wd, h: num ? 46 : 42, r: 8, main: 'CENTER', cross: 'CENTER', fill: ch === '' ? undefined : C.s3 });
      if (ch.trim()) tx(kk, ch, { s: num ? 22 : 17, w: 'r', c: C.t2 });
    }
  }
  return k;
}
function field(par, val, o) {
  o = o || {};
  const f = box(par, { dir: 'H', w: 'fill', h: o.h || 56, r: 18, pad: [0, 18], gap: 10, cross: 'CENTER', fill: C.s1, stroke: o.on ? C.lime : C.tx, sa: o.on ? 0.9 : 0.08, sw: o.on ? 1.5 : 1, glow: o.on ? [C.lime, 0.18, 16] : undefined });
  if (o.icon) ic(f, o.icon, 20, o.on ? C.lime : C.t3);
  tx(f, val, { s: 16, w: 'm', c: o.ph ? C.t4 : C.tx, mono: o.mono });
  if (o.on) box(f, { w: 2, h: 22, r: 1, fill: C.lime });
  return f;
}
function cta(par, label, o) { o = o || {}; const b = pill(par, label, Object.assign({ h: 56, fill: C.lime, c: C.bg, ts: 17, tw: 'b', glow: [C.lime, 0.35, 24] }, o)); if (o.full !== false && inAL(b)) b.layoutSizingHorizontal = 'FILL'; return b; }
// 组件页：variants = [['State=Idle', () => 节点], ...]，节点转成主组件后合成组件集，按列往下排
let CY = 0, CX = 0;
function makeSet(PG, name, variants, desc) {
  for (const n of PG.children.slice()) if (n.name === name) n.remove();
  const cs = variants.map(([vn, build]) => { const f = build(PG); const c = figma.createComponentFromNode(f); c.name = vn; return c; });
  let node;
  if (cs.length === 1 && !variants[0][0].includes('=')) { node = cs[0]; node.name = name; }
  else {
    node = figma.combineAsVariants(cs, PG);
    node.name = name;
    node.layoutMode = 'HORIZONTAL'; node.itemSpacing = 24; node.paddingTop = node.paddingBottom = node.paddingLeft = node.paddingRight = 28;
    node.counterAxisAlignItems = 'CENTER'; node.layoutSizingHorizontal = 'HUG'; node.layoutSizingVertical = 'HUG';
    node.fills = [p('#08080B')]; node.cornerRadius = 28; node.strokes = [p(C.vio, 0.5)]; node.dashPattern = [6, 4];
  }
  if (desc) node.description = desc;
  tx(PG, name, { s: 16, w: 'b', c: C.lime, x: CX, y: CY });
  node.x = CX; node.y = CY + 28;
  CY += node.height + 80;
  for (const k of Object.keys(COMP)) if (k === name || k.startsWith(name + '/')) delete COMP[k];
  for (const c of cs) COMP[cs.length === 1 && node === c ? name : name + '/' + c.name] = c;
  return node;
}
function wipeLabels(PG, x) { for (const n of PG.children.slice()) if (n.type === 'TEXT' && Math.abs(n.x - x) < 1) n.remove(); }
// 界面脚本常用摆放：顶栏贴 y=40，语音坞让横条落在 y=706
const TB = (ph, kind, t, o) => U(ph, 'TopBar/Kind=' + kind, Object.assign({ t: t || {}, x: 0, y: 40 }, o || {}));
const DK = (ph, st, o) => U(ph, 'Dock/State=' + st, Object.assign({ x: 16, y: 676 }, o || {}));
const BTN = (par, label, o) => { o = o || {}; const b = U(par, 'Button/Kind=' + (o.k || 'Primary') + ', Size=' + (o.sz || 'L'), { t: { label }, show: o.icon ? ['icon'] : [], ic: o.icon ? { icon: [o.icon, { Primary: C.bg, Secondary: C.tx, Tint: C.lime, Coach: C.bg, Danger: C.red }[o.k || 'Primary']] } : {}, x: o.x, y: o.y }); if (o.w === 'fill') b.layoutSizingHorizontal = 'FILL'; if (o.grow) b.layoutGrow = 1; return b; };
