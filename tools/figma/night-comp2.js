// 夜光 · 组件 2：按钮、表单、玩法、会话、复盘读数。
const PG = stage('21 · 夜光 · 组件');
await figma.setCurrentPageAsync(PG);
CX = 1500; CY = 560; wipeLabels(PG, CX);

const KIND = { Primary: [C.lime, 1, C.bg, [C.lime, 0.35, 24]], Secondary: [C.s2, 1, C.tx], Tint: [C.lime, 0.16, C.lime], Coach: [C.lav, 1, C.bg, [C.lav, 0.35, 24]], Danger: [C.red, 0.16, C.red] };
const btn = (k, sz) => pg => {
  const m = KIND[k], h = sz === 'L' ? 56 : 40;
  const f = box(pg, { dir: 'H', h, w: sz === 'L' ? 312 : undefined, pad: [0, sz === 'L' ? 24 : 16], gap: 8, r: h / 2, main: 'CENTER', cross: 'CENTER', fill: m[0], fa: m[1], glow: sz === 'L' ? m[3] : undefined });
  const i = ic(f, 'add', sz === 'L' ? 22 : 18, m[2]); i.visible = false;
  tx(f, k === 'Danger' ? '删除账号' : sz === 'L' ? '开始说话' : '跟读', { s: sz === 'L' ? 17 : 14, w: 'b', c: m[2], n: 'label' });
  return f;
};
const BV = [];
for (const k of Object.keys(KIND)) for (const sz of ['L', 'M']) BV.push(['Kind=' + k + ', Size=' + sz, btn(k, sz)]);
makeSet(PG, 'Button', BV, 'Primary 青柠只给当前屏最重要的一个动作；Coach 薰衣草用于开启训练；图标层 icon 默认隐藏');

const ibv = k => pg => { const m = { Plain: [undefined, C.t2], Surface: [C.s1, C.t2], Tint: [C.lime, C.lime], Solid: [C.lime, C.bg] }[k]; const b = ib(pg, 'search', { s: 40, is: 20, fill: m[0], fa: k === 'Tint' ? 0.16 : 1, c: m[1] }); return b; };
makeSet(PG, 'IconButton', ['Plain', 'Surface', 'Tint', 'Solid'].map(k => ['Kind=' + k, ibv(k)]), '40 圆钮，图标层 icon 可换');

makeSet(PG, 'StatChip', [['StatChip', pg => pill(pg, '12 天', { h: 32, icon: 'fire', ic: C.amber, fill: C.s1, c: C.tx })]], '连续天数、今日时长、待复习数');

const fld = st => pg => {
  const on = st === 'Focus', er = st === 'Error';
  const f = box(pg, { dir: 'H', w: 312, h: 56, r: 18, pad: [0, 18], gap: 10, cross: 'CENTER', fill: C.s1, stroke: er ? C.red : on ? C.lime : C.tx, sa: on || er ? 0.9 : 0.08, sw: on || er ? 1.5 : 1, glow: on ? [C.lime, 0.18, 16] : undefined });
  ic(f, 'mail', 20, on ? C.lime : er ? C.red : C.t3);
  tx(f, st === 'Idle' ? '邮箱' : 'you@mail.com', { s: 16, w: 'r', c: st === 'Idle' ? C.t4 : C.tx, n: 'value' });
  if (on) box(f, { w: 2, h: 22, r: 1, fill: C.lime, n: 'caret' });
  return f;
};
makeSet(PG, 'Field', ['Idle', 'Focus', 'Error'].map(s => ['State=' + s, fld(s)]), '输入框');

const cell = st => pg => { const on = st === 'Focus'; const c = box(pg, { dir: 'H', w: 44, h: 58, r: 16, main: 'CENTER', cross: 'CENTER', fill: st === 'Filled' ? C.s2 : C.s1, stroke: on ? C.lime : C.tx, sa: on ? 1 : 0.08, sw: on ? 1.5 : 1, glow: on ? [C.lime, 0.25, 14] : undefined }); if (st === 'Filled') tx(c, '4', { s: 26, w: 'b', mono: 1, n: 'digit' }); if (on) box(c, { w: 2, h: 24, r: 1, fill: C.lime }); return c; };
makeSet(PG, 'CodeCell', ['Filled', 'Focus', 'Empty'].map(s => ['State=' + s, cell(s)]), '6 位验证码单格');

makeSet(PG, 'Check', [['State=On', pg => ib(pg, 'check', { s: 22, is: 14, fill: C.lime, c: C.bg })], ['State=Off', pg => { const f = box(pg, { w: 22, h: 22, r: 11, stroke: C.t4, sw: 2 }); return f; }]]);

const seg = a => pg => {
  const f = box(pg, { dir: 'H', w: 320, h: 44, r: 22, pad: 4, gap: 4, fill: C.s1 });
  ['地道表达', '高级表达'].forEach((s, i) => { const on = (i === 0) === (a === 'Left'); const b = pill(f, s, { h: 36, fill: on ? C.lime : undefined, c: on ? C.bg : C.t3, tn: i ? 'right' : 'left' }); b.layoutGrow = 1; });
  return f;
};
makeSet(PG, 'Segmented', [['Active=Left', seg('Left')], ['Active=Right', seg('Right')]], '两档切换');

const mode = st => pg => {
  const on = st === 'On';
  const m = box(pg, { dir: 'V', w: 136, h: 168, pad: 16, r: 26, main: 'SPACE_BETWEEN', fill: on ? C.lime : C.s1, glow: on ? [C.lime, 0.35, 26] : undefined, stroke: on ? undefined : C.tx, sa: 0.06 });
  const t = ib(m, 'chats', { s: 44, is: 22, fill: on ? C.bg : C.lav, fa: on ? 1 : 0.16, c: on ? C.lime : C.lav }); t.name = 'tile';
  const tt = box(m, { dir: 'V', gap: 2 });
  tx(tt, '自由对练', { s: 18, w: 'b', serif: 1, c: on ? C.bg : C.tx, n: 'name' });
  tx(tt, '不限时', { s: 13, w: 'r', c: on ? C.bg : C.t3, a: on ? 0.7 : 1, n: 'meta' });
  return m;
};
makeSet(PG, 'ModeCard', [['State=On', mode('On')], ['State=Off', mode('Off')]], '空舞台横滑的玩法卡；tile 底色与图标随玩法换');

const mrow = st => pg => {
  const on = st === 'On';
  const r = box(pg, { dir: 'H', w: 328, pad: [10, 12], gap: 12, r: 20, cross: 'CENTER', fill: on ? C.s2 : undefined, stroke: on ? C.lav : undefined, sa: 0.5 });
  ib(r, 'target', { s: 40, is: 20, fill: C.lav, fa: 0.16, c: C.lav }).name = 'tile';
  tx(r, '语块特训', { s: 16, w: 's', n: 'name' }).layoutGrow = 1;
  tx(r, '15 分钟', { s: 13, w: 'm', c: C.t3, n: 'meta' });
  return r;
};
makeSet(PG, 'ModeRow', [['State=On', mrow('On')], ['State=Off', mrow('Off')]], '新会话面板里的玩法行');

const srow = st => pg => {
  const on = st === 'On';
  const r = box(pg, { dir: 'H', w: 268, h: 56, pad: [0, 10], gap: 12, r: 18, cross: 'CENTER', fill: on ? C.s2 : undefined, stroke: on ? C.lime : undefined, sa: 0.3 });
  ib(r, 'chats', { s: 36, is: 18, fill: C.lime, fa: 0.16, c: C.lime }).name = 'tile';
  const m = box(r, { dir: 'V', grow: 1, main: 'CENTER' }); m.layoutGrow = 1;
  tx(m, 'Morning chat', { s: 15, w: on ? 'm' : 'r', lh: 22, n: 'name' }); tx(m, '语块特训', { s: 12, w: 'r', c: C.t3, n: 'meta' });
  tx(r, '86', { s: 15, w: 'm', mono: 1, c: C.lime, n: 'score' });
  return r;
};
makeSet(PG, 'SessionRow', [['State=On', srow('On')], ['State=Off', srow('Off')]], '会话记录行：玩法色块 · 名称 · 非自由模式副标（自由对练隐藏） · 均分（≥85 青柠，70–84 琥珀，<70 红）');

makeSet(PG, 'SheetHeader', [['SheetHeader', pg => {
  const f = box(pg, { dir: 'V', w: 320, gap: 10 });
  const hd = box(f, { dir: 'H', w: 'fill', main: 'CENTER' }); box(hd, { w: 40, h: 4, r: 2, fill: C.t4 });
  const h = box(f, { dir: 'H', w: 'fill', cross: 'CENTER' });
  tx(h, '第 4 回合', { s: 22, w: 's', serif: 1, n: 'title' }).layoutGrow = 1;
  ib(h, 'dismiss', { s: 36, is: 18, fill: C.s1, c: C.t2 }).name = 'close';
  return f;
}]], '底部面板抓手与标题');

const gauge = k => pg => {
  const c = k === 'Sound' ? C.pink : C.lav;
  const g = box(pg, { dir: 'V', w: 154, gap: 6, pad: [16, 14], cross: 'CENTER', r: 26, fill: C.s1 });
  const w = box(g, { w: 96, h: 96 });
  ring(w, 96, C.tx, 8, { a: 0.07, x: 0, y: 0 });
  const a = ring(w, 96, c, 8, { arc: k === 'Sound' ? 0.86 : 0.64, x: 0, y: 0 }); a.strokeCap = 'ROUND'; a.name = 'arc';
  const v = tx(w, k === 'Sound' ? '86' : '64', { s: 34, w: 'b', ls: -2, x: 0, y: 26, al: 'CENTER', n: 'value' }); v.textAutoResize = 'NONE'; v.resize(96, 44);
  tx(g, k === 'Sound' ? '发音' : '语法', { s: 13, w: 's', c, n: 'label' });
  return g;
};
makeSet(PG, 'Gauge', [['Kind=Sound', gauge('Sound')], ['Kind=Grammar', gauge('Grammar')]], '成绩环；arc 层按分值改弧长');

makeSet(PG, 'MetricBar', [['MetricBar', pg => {
  const r = box(pg, { dir: 'H', w: 288, gap: 10, cross: 'CENTER' });
  const l = tx(r, '准确', { s: 13, w: 'm', c: C.t3, n: 'label' }); l.textAutoResize = 'NONE'; l.resize(32, 18);
  const tr = box(r, { n: 'track', w: 170, h: 8, r: 4, fill: C.tx, fa: 0.07, grow: 1 });
  box(tr, { n: 'fill', w: 150, h: 8, r: 4, fill: C.pink, x: 0, y: 0 });
  tx(r, '88', { s: 13, w: 'b', mono: 1, n: 'value' });
  tx(r, '+6', { s: 12, w: 'b', c: C.lime, n: 'delta' });
  return r;
}]], '发音分项；fill 宽度 = 分值 × 1.7，delta 只在跟读后出现');

const word = lv => pg => pill(pg, lv === 'Good' ? 'night' : lv === 'Weak' ? 'barking' : 'neighbor', { h: 30, ts: 14, tw: 'm', tn: 'word', fill: lv === 'Good' ? C.s3 : C.pink, fa: lv === 'Weak' ? 0.35 : 1, c: lv === 'Bad' ? C.bg : C.t2 });
makeSet(PG, 'WordChip', [['Level=Good', word('Good')], ['Level=Weak', word('Weak')], ['Level=Bad', word('Bad')]], '逐词发音热度：≥75 平常，65–74 浅粉，<65 实粉');
return { y: CY };
