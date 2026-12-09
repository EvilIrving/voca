// 夜光 · 规范：建「Night」变量集合、文字样式、效果样式，再画一张规范板。重复执行只补缺、不重复建。
const PG = stage('20 · 夜光 · 规范');
await figma.setCurrentPageAsync(PG);

// ---------- 变量 ----------
const cols = await figma.variables.getLocalVariableCollectionsAsync();
const col = cols.find(c => c.name === 'Night') || figma.variables.createVariableCollection('Night');
if (col.modes[0].name !== 'Dark') col.renameMode(col.modes[0].modeId, 'Dark');
const mode = col.modes[0].modeId;
const have = {};
for (const id of col.variableIds) { const v = await figma.variables.getVariableByIdAsync(id); have[v.name] = v; }
const TOK = [
  ['color/bg', C.bg], ['color/surface-1', C.s1], ['color/surface-2', C.s2], ['color/surface-3', C.s3], ['color/line', C.line],
  ['color/text-1', C.tx], ['color/text-2', C.t2], ['color/text-3', C.t3], ['color/text-4', C.t4],
  ['color/you-lime', C.lime], ['color/coach-violet', C.vio], ['color/sound-pink', C.pink], ['color/grammar-lavender', C.lav],
  ['color/danger', C.red], ['color/streak-amber', C.amber]
];
for (const [n, h] of TOK) {
  const v = have[n] || figma.variables.createVariable(n, col, 'COLOR');
  v.setValueForMode(mode, hx(h));
  v.scopes = ['ALL_FILLS', 'STROKE_COLOR', 'EFFECT_COLOR'];
}
const NUM = [['radius/chip', 14, 'CORNER_RADIUS'], ['radius/bubble', 22, 'CORNER_RADIUS'], ['radius/card', 24, 'CORNER_RADIUS'], ['radius/sheet', 32, 'CORNER_RADIUS'],
  ['space/edge', 20, 'GAP'], ['space/stack', 12, 'GAP'], ['space/inline', 8, 'GAP'], ['size/orb', 76, 'WIDTH_HEIGHT'], ['size/orb-live', 104, 'WIDTH_HEIGHT'], ['size/dock', 68, 'WIDTH_HEIGHT']];
for (const [n, val, sc] of NUM) { const v = have[n] || figma.variables.createVariable(n, col, 'FLOAT'); v.setValueForMode(mode, val); v.scopes = [sc]; }

// ---------- 文字样式 ----------
const ts = await figma.getLocalTextStylesAsync();
const TS = [
  ['Night/Display', 'Newsreader', 'Bold', 64, 68, -2.5],
  ['Night/Tagline', 'Newsreader', 'Italic', 22, 30, 0],
  ['Night/Title', 'Noto Serif SC', 'Bold', 32, 42, 0],
  ['Night/Heading', 'Noto Serif SC', 'SemiBold', 22, 30, 0],
  ['Night/Metric', 'Inter', 'Bold', 64, 68, -2],
  ['Night/Chat', 'Inter', 'Regular', 16, 25, 1],
  ['Night/Chat CN', 'Noto Sans SC', 'Regular', 15, 24, 1.5],
  ['Night/Body', 'Inter', 'Regular', 14, 22, 0],
  ['Night/Label', 'Inter', 'Medium', 12, 16, 1],
  ['Night/Label CN', 'Noto Sans SC', 'Medium', 12, 16, 0],
  ['Night/Timer', 'IBM Plex Mono', 'Medium', 56, 64, 0],
  ['Night/IPA', 'Inter', 'Medium', 15, 20, 2]
];
for (const [n, fa, st, sz, lh, ls] of TS) {
  const s = ts.find(x => x.name === n) || figma.createTextStyle();
  s.name = n; s.fontName = ff(fa, st); s.fontSize = sz; s.lineHeight = { unit: 'PIXELS', value: lh }; s.letterSpacing = { unit: 'PERCENT', value: ls };
}
// ---------- 效果样式 ----------
const es = await figma.getLocalEffectStylesAsync();
const ES = [['Night/Glow You', [sh(C.lime, 0.55, 27)]], ['Night/Glow Coach', [sh(C.vio, 0.4, 28)]], ['Night/Glow Sound', [sh(C.pink, 0.45, 26)]],
  ['Night/Float', [sh('#000000', 0.5, 32, 12)]], ['Night/Frost', [{ type: 'BACKGROUND_BLUR', radius: 20, visible: true }]]];
for (const [n, fx] of ES) { const s = es.find(x => x.name === n) || figma.createEffectStyle(); s.name = n; s.effects = fx; }

// ---------- 规范板 ----------
wipe(PG, 'NIGHT 规范');
const B = box(PG, { n: 'NIGHT 规范', dir: 'V', w: 1680, pad: 72, gap: 56, r: 48, fill: '#08080B' });
B.x = 0; B.y = 0;
const hd = box(B, { dir: 'V', gap: 10 });
tx(hd, 'VOCA · NIGHT', { s: 14, w: 'b', c: C.lime, ls: 14 });
tx(hd, '夜光设计规范', { s: 48, w: 'b', serif: 1 });
tx(hd, '颜色就是身份：青柠是你，紫光是陪练，粉色是发音，薰衣草是语法。屏幕上只有四类字——身份与状态、说话内容、动作词、评测数据。', { s: 16, w: 'r', c: C.t3, wd: 1100 });

function sec(title) { const s = box(B, { dir: 'V', gap: 20, w: 'fill' }); tx(s, title, { s: 24, w: 'b', serif: 1 }); return s; }

const s1 = sec('颜色 · 身份');
const r1 = box(s1, { dir: 'H', gap: 20 });
for (const [c, who, tok] of [[C.lime, '你', 'you-lime'], [C.vio, '陪练', 'coach-violet'], [C.pink, '发音', 'sound-pink'], [C.lav, '语法', 'grammar-lavender']]) {
  const k = box(r1, { dir: 'V', w: 360, h: 220, pad: 24, r: 32, main: 'SPACE_BETWEEN', fill: c, glow: [c, 0.35, 30] });
  tx(k, who, { s: 40, w: 'b', c: C.bg });
  const b = box(k, { dir: 'V', gap: 2 }); tx(b, tok, { s: 15, w: 's', c: C.bg }); tx(b, c, { s: 14, mono: 1, c: C.bg, a: 0.7 });
}
const r2 = box(s1, { dir: 'H', gap: 12 });
for (const [c, n] of [[C.bg, 'bg'], [C.s1, 'surface-1'], [C.s2, 'surface-2'], [C.s3, 'surface-3'], [C.tx, 'text-1'], [C.t2, 'text-2'], [C.t3, 'text-3'], [C.t4, 'text-4'], [C.red, 'danger'], [C.amber, 'streak-amber']]) {
  const k = box(r2, { dir: 'V', w: 140, gap: 8 });
  box(k, { w: 140, h: 80, r: 20, fill: c, stroke: C.tx, sa: 0.08 });
  tx(k, n, { s: 13, w: 's', c: C.t2 }); tx(k, c, { s: 12, mono: 1, c: C.t4 });
}

const s2 = sec('字体');
const r3 = box(s2, { dir: 'H', gap: 40 });
const tl = box(r3, { dir: 'V', gap: 14, w: 760 });
for (const [n, sz, w, sample, extra] of [
  ['Display 64 · Newsreader Bold', 64, 'b', 'Voca', { serif: 1, lh: 68, ls: -2.5 }],
  ['Title 32 · Noto Serif SC', 32, 'b', '选择服务 Choose', { serif: 1, lh: 42 }],
  ['Heading 22 · Noto Serif SC', 22, 's', '第 4 回合', { serif: 1, lh: 30 }],
  ['Chat 16/25 · Inter Regular', 16, 'r', 'Did you get a chance to talk to your neighbor?', { lh: 25, ls: 1 }],
  ['Chat CN 15/24 · Noto Sans SC', 15, 'r', '昨晚的事，用过去式', { lh: 24, ls: 1.5 }],
  ['Label 12 · Inter / Sans SC', 12, 'm', '发音 86 · 语法 2 处', { lh: 16 }]
]) {
  const r = box(tl, { dir: 'H', gap: 24, cross: 'CENTER' }); tx(r, n, { s: 12, w: 'm', c: C.t4 }).resize(220, 16); tx(r, sample, Object.assign({ s: sz, w }, extra));
}
const mono = box(r3, { dir: 'V', gap: 14 });
tx(mono, 'Timer 56 · IBM Plex Mono', { s: 12, w: 'm', c: C.t4 }); tx(mono, '0:07,4', { s: 56, mono: 1, w: 'm' });
tx(mono, 'IPA 15 · Inter Medium', { s: 12, w: 'm', c: C.t4 }); tx(mono, '/ˈneɪ.bɚ/  /ð/', { s: 18, w: 'm', ls: 2, c: C.pink });

const s3 = sec('形状 · 光');
const r4 = box(s3, { dir: 'H', gap: 28, cross: 'CENTER' });
for (const [r, n] of [[14, 'chip 14'], [22, 'bubble 22'], [24, 'card 24'], [32, 'sheet 32']]) { const k = box(r4, { dir: 'V', gap: 8, cross: 'CENTER' }); box(k, { w: 120, h: 80, r, fill: C.s2, stroke: C.tx, sa: 0.1 }); tx(k, n, { s: 12, w: 'm', c: C.t3 }); }
const og = box(r4, { dir: 'H', w: 120, h: 120, main: 'CENTER', cross: 'CENTER' });
box(og, { dir: 'H', w: 76, h: 76, r: 38, fill: C.lime, glow: [C.lime, 0.55, 27] });
tx(r4, 'Glow You · 只给你能按的那颗', { s: 13, w: 'm', c: C.t3 });
const fr = box(r4, { dir: 'H', w: 200, h: 68, r: 34, fill: C.s1, fa: 0.92, stroke: C.tx, sa: 0.06, main: 'CENTER', cross: 'CENTER' });
tx(fr, 'Frost 20 · 语音坞', { s: 13, w: 'm', c: C.t3 });

// 语音输入：一颗圆钮三种用法。点一下就是免手持，长段输出不必一直按着，也不必上滑找锁
const s4 = sec('语音输入 · 一颗圆钮，三种用法');
const flow = box(s4, { dir: 'V', gap: 16 });
function node(par, label, c, sub) { const n = box(par, { dir: 'V', gap: 4, pad: [14, 20], r: 20, fill: c ? c : C.s2, fa: c ? 0.14 : 1, stroke: c || C.tx, sa: c ? 0.6 : 0.1 }); tx(n, label, { s: 16, w: 'b', c: c || C.tx }); if (sub) tx(n, sub, { s: 12, w: 'm', c: C.t3 }); return n; }
const arrow = (par, s) => { const a = box(par, { dir: 'V', gap: 2, cross: 'CENTER' }); tx(a, s, { s: 12, w: 'm', c: C.t3 }); tx(a, '⟶', { s: 20, w: 'm', c: C.t3 }); };
const lane = (title, steps) => { const f = box(flow, { dir: 'H', gap: 14, cross: 'CENTER' }); const t = box(f, { dir: 'V', w: 150 }); tx(t, title, { s: 14, w: 'b', c: C.lime }); for (const st of steps) typeof st === 'string' ? arrow(f, st) : node(f, ...st); };
lane('短句 · 按住', [['空闲'], '按住 ≥ 190ms', ['按住说', C.lime, '圆钮 104 跟手'], '松手', ['发送', C.lime], '滑出圆钮再松手', ['作废', C.red]]);
lane('长段 · 点一下', [['空闲'], '点一下 < 190ms', ['免手持', C.lime, '最长 5 分钟 · 进度环'], '点圆钮', ['发送', C.lime], '点 ✕', ['作废', C.red]]);
lane('先看再发', [['免手持'], '点「转文字」', ['转写草稿', C.lav, '轻触任意词改字'], '点发送', ['发送', C.lime]]);
lane('听一遍', [['免手持'], '点暂停', ['试听', C.lav, '时间轴可拖'], '继续 / 发送 / 删除', ['回到免手持 · 发送 · 作废']]);
tx(s4, '点一下等于旧方案里的「按住再上滑锁定」，一步到位；按住保留给一两句的快速回合。转写草稿是唯一允许改字的入口，改完仍由你点发送，回合始终手动结束。剩余 30 秒时进度环转琥珀色，到 5 分钟自动停在免手持并等你决定。', { s: 14, w: 'r', c: C.t3, wd: 1300 });

const s5 = sec('动效');
const r5 = box(s5, { dir: 'H', gap: 16, wrap: 16, w: 'fill' });
for (const [n, d, c] of [
  ['圆钮呼吸', '半径随电平 1.0–1.35×，电平平滑 0.9 / 0.1；仅留圆钮自身发光，无外侧细线光圈', C.lime],
  ['气泡弹入', '弹簧 刚度 420 阻尼比 0.7；缩放 0.92→1，位移 12→0', C.lime],
  ['成绩芯片', '回合评完后自左向右逐枚弹出，间隔 90ms，缩放 0.6→1.08→1', C.pink],
  ['朗读点亮', '读过的词转亮白，当前词青柠下划线，陪练气泡紫光描边随声音明灭', C.vio],
  ['面板升起', '复盘与玩法面板 320ms，cubic-bezier(0.16, 1, 0.3, 1)，背后压暗 50%', C.lav],
  ['跟读涨幅', '分数 600ms 递增并回弹 1.08，涨幅胶囊随后弹出，8 颗彩屑 900ms 散开', C.pink],
  ['语块入库', '语块胶囊沿弧线飞进语音坞右侧牌堆，角标弹跳 1→1.3→1', C.lime],
  ['按压', '整体下沉 2dp、亮度 −8%，不缩放', C.t2]]) {
  const k = box(r5, { dir: 'V', w: 372, gap: 10, pad: 22, r: 26, fill: C.s1, stroke: C.tx, sa: 0.06 });
  const h = box(k, { dir: 'H', gap: 10, cross: 'CENTER' }); dot(h, 10, c, { glow: 0.8 }); tx(h, n, { s: 17, w: 'b' });
  tx(k, d, { s: 13, w: 'r', c: C.t3, wd: 328, lh: 20 });
}
return { board: B.id, vars: col.variableIds.length };
