// 夜光 · D 排：回合复盘与跟读。点你气泡下的任一芯片进来，整页从底部升起。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'D · 复盘', '把一回合拆成看得见的分数，再给一次重来的机会', '复盘页自上而下：原声复听、两枚成绩环、发音分项、逐词热度、语法与改写；改写可朗读、可跟读，跟读完立刻拿到新分数和涨幅，旧分数变成要超越的对象。', 3450, 4);

function sheet(ph, title) {
  box(ph, { w: 360, h: 792, fill: '#000000', fa: 0.5, x: 0, y: 0 });
  const s = box(ph, { n: 'sheet', dir: 'V', w: 360, h: 740, pad: [12, 20, 24, 20], gap: 14, rs: [32, 32, 0, 0], fill: C.bg, stroke: C.tx, sa: 0.06, clip: true, x: 0, y: 52 });
  blob(s, 200, -140, 280, C.pink, 0.16);
  U(s, 'SheetHeader', { t: { title }, w: 'fill' });
  return s;
}
const gauge = (par, k, v) => U(par, 'Gauge/Kind=' + k, { t: { value: String(v) }, arc: { arc: v / 100 }, grow: 1 });
const metric = (par, l, v, d) => U(par, 'MetricBar', { t: { label: l, value: String(v), delta: d || '' }, size: { fill: [Math.round(v * 1.7), 8] }, hide: d ? [] : ['delta'], w: 'fill' });

{
  const ph = slot(bd, 0, 'D1 · 回合复盘');
  const s = sheet(ph, '第 4 回合');
  const o = card(s, { gap: 12, pad: 14, r: 22 });
  const r = box(o, { dir: 'H', w: 'fill', gap: 10, cross: 'CENTER' });
  U(r, 'IconButton/Kind=Solid', { ic: { icon: ['play', C.bg] } });
  wave(r, WV(28), { h: 26, bw: 3, gap: 2 });
  tx(r, '0:06', { s: 12, mono: 1, c: C.t3 });
  tx(o, 'I sleep not so good, my neighbor dog is barking all night.', { s: 15, w: 'm', wd: 'fill', lh: 22, c: C.t2, hl: [['sleep not so good', C.red], ['neighbor dog', C.red]] });
  const g = box(s, { dir: 'H', w: 'fill', gap: 12 });
  gauge(g, 'Sound', 86); gauge(g, 'Grammar', 64);
  const m = card(s, { gap: 10, r: 22 });
  metric(m, '准确', 88); metric(m, '流利', 82); metric(m, '韵律', 79);
  const wh = card(s, { gap: 10, r: 22 });
  const ws = box(wh, { dir: 'H', w: 'fill', gap: 6, wrap: 6 });
  [['I', 96], ['sleep', 90], ['not', 92], ['so', 88], ['good', 84], ['my', 95], ['neighbor', 58], ['dog', 81], ['is', 93], ['barking', 71], ['all', 90], ['night', 87]].forEach(([w, v]) => U(ws, 'WordChip/Level=' + (v < 65 ? 'Bad' : v < 75 ? 'Weak' : 'Good'), { t: { word: w } }));
  const tip = box(wh, { dir: 'H', w: 'fill', gap: 10, pad: [10, 12], r: 16, fill: C.pink, fa: 0.1, cross: 'CENTER' });
  tx(tip, '/ˈneɪ.bɚ/', { s: 15, mono: 1, w: 'm', c: C.pink });
  tx(tip, 'ɚ 读成了 a', { s: 13, w: 'm', c: C.t2 }).layoutGrow = 1;
  ib(tip, 'speaker', { s: 32, is: 16, fill: C.pink, fa: 0.18, c: C.pink });
}
{
  const ph = slot(bd, 1, 'D2 · 语法与改写');
  const s = sheet(ph, '第 4 回合');
  const gr = card(s, { gap: 10, r: 22, fill: C.lav, fa: 0.08, stroke: C.lav, sa: 0.25 });
  const gh = box(gr, { dir: 'H', w: 'fill', cross: 'CENTER' });
  tx(gh, '语法', { s: 15, w: 'b', c: C.lav }).layoutGrow = 1;
  pill(gh, '2 处', { h: 24, fill: C.lav, c: C.bg, ts: 12 });
  for (const [a, b, c] of [['sleep', 'slept', '昨晚的事，用过去式'], ['neighbor dog', 'neighbor’s dog', '所属关系要加 ’s']]) {
    const r = box(gr, { dir: 'V', gap: 4, w: 'fill' });
    tx(r, a + '  →  ' + b, { s: 15, w: 's', hl: [[a, C.red], [b, C.lime]] });
    tx(r, c, { s: 13, w: 'r', c: C.t3 });
  }
  U(s, 'Segmented/Active=Left', { w: 'fill' });
  const rw = card(s, { gap: 12, r: 22, stroke: C.lime, sa: 0.3 });
  tx(rw, 'I slept badly — my neighbor’s dog was barking all night.', { s: 18, w: 's', wd: 'fill', lh: 26, hl: [['slept badly', C.lime], ['neighbor’s', C.lime]] });
  tx(rw, 'slept badly 比 not so good 更像日常口语', { s: 13, w: 'r', c: C.t3, wd: 'fill' });
  const ac = box(rw, { dir: 'H', w: 'fill', gap: 10 });
  BTN(ac, '朗读', { k: 'Secondary', sz: 'M', icon: 'speaker', grow: 1 });
  BTN(ac, '跟读', { k: 'Tint', sz: 'M', icon: 'mic', grow: 1 });
  const ft = box(ph, { dir: 'H', w: 320, gap: 10, x: 20, y: 712 });
  BTN(ft, '继续对话', { k: 'Secondary', grow: 1 });
  BTN(ft, '收进语块', { icon: 'bookmark', grow: 1 });
}
{
  const ph = slot(bd, 2, 'D3 · 跟读中', { g1: C.lime, a1: 0.2, a2: 0.2 });
  TB(ph, 'Close', { title: '跟读' });
  tx(ph, 'I slept badly — my neighbor’s dog was barking all night.', { s: 30, w: 'b', lh: 40, x: 24, y: 150, wd: 312, c: C.t4, hl: [['I slept badly — my neighbor’s', C.tx], ['dog', C.lime]] });
  tx(ph, '0:03', { s: 18, w: 'm', mono: 1, c: C.t2, x: 160, y: 420 });
  wave(ph, WV(36), { x: 30, y: 460, h: 56, bw: 4, gap: 4, cut: 22 });
  ring(ph, 170, C.lime, 2, { a: 0.25, x: 95, y: 594 });
  U(ph, 'Orb/State=Stop', { x: 128, y: 627 });
}
{
  const ph = slot(bd, 3, 'D4 · 跟读结果', { g1: C.pink, a1: 0.3, a2: 0.2 });
  TB(ph, 'Close', { title: '跟读' });
  [[60, 150, C.lime, 10], [290, 170, C.pink, 12], [80, 300, C.lav, 8], [280, 300, C.amber, 9], [40, 230, C.pink, 6], [318, 240, C.lime, 6]].forEach(([x, y, c, d]) => dot(ph, d, c, { x, y, glow: 0.6 }));
  box(ph, { w: 18, h: 18, r: 4, fill: C.lav, x: 120, y: 132 }).rotation = 30;
  box(ph, { w: 14, h: 14, r: 3, fill: C.lime, x: 250, y: 330 }).rotation = -20;
  tx(ph, '92', { s: 120, w: 'x', c: C.pink, x: 104, y: 150, ls: -4 });
  pill(ph, '+6', { h: 34, fill: C.lime, c: C.bg, ts: 16, tw: 'b', icon: 'up', is: 16, x: 232, y: 170 });
  tx(ph, '发音', { s: 15, w: 's', c: C.t3, x: 162, y: 312 });
  const col = box(ph, { dir: 'V', gap: 12, w: 320, x: 20, y: 360 });
  const m = card(col, { gap: 10, r: 22 });
  metric(m, '准确', 94, '+6'); metric(m, '流利', 90, '+8'); metric(m, '韵律', 86, '+7');
  const tip = card(col, { dir: 'H', gap: 10, pad: [12, 14], r: 20, cross: 'CENTER' });
  tx(tip, '/ð/', { s: 18, mono: 1, w: 'm', c: C.pink });
  tx(tip, 'the 的 th 舌尖轻触上齿', { s: 13, w: 'm', c: C.t2 }).layoutGrow = 1;
  const ft = box(ph, { dir: 'H', w: 320, gap: 10, x: 20, y: 712 });
  BTN(ft, '再来一次', { k: 'Secondary', icon: 'retry', grow: 1 });
  BTN(ft, '完成', { grow: 1 });
}
return { row: bd.id };
