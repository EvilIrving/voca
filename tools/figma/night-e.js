// 夜光 · E 排：语块。从对话里收来的表达在这里排队，盲测把它们重新叫出来。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'E · 语块', '收进来的不是单词，是下次能脱口而出的整块', '每张卡三格掌握度：待激活、提示后用出、主动用出。待复习的语块会悄悄混进自由对练；想检验就开盲测，陪练给场景不给答案，卡住时按情境、首词、完整三阶提示。', 4600, 4);

const chunkCard = (par, c, ipa, cn, eg, lv, st) => U(par, 'ChunkCard/State=' + (st || 'Default'), { t: { chunk: c, ipa, cn, eg: [eg, [[c, C.lime, 'm']]] }, swap: { 'Level=Hinted': 'Mastery/Level=' + lv } });
{
  const ph = slot(bd, 0, 'E1 · 语块库');
  TB(ph, 'Back', { title: '语块' });
  const col = box(ph, { dir: 'V', gap: 12, w: 320, x: 20, y: 100 });
  const hero = box(col, { dir: 'H', w: 'fill', pad: [14, 14, 14, 18], gap: 12, r: 24, cross: 'CENTER', fill: C.pink, fa: 0.1, stroke: C.pink, sa: 0.35 });
  ic(hero, 'flash', 22, C.pink);
  tx(hero, '待复习 3', { s: 16, w: 'b' }).layoutGrow = 1;
  BTN(hero, '盲测', { k: 'Coach', sz: 'M' }).fills = [p(C.pink)];
  const tabs = box(col, { dir: 'H', gap: 8 });
  pill(tabs, '全部 48', { h: 34, fill: C.tx, c: C.bg }); pill(tabs, '今天 2', { h: 34, fill: C.s1, c: C.t2 }); pill(tabs, '待复习 5', { h: 34, fill: C.s1, c: C.t2 });
  tx(col, '今天', { s: 12, w: 's', c: C.t4 });
  chunkCard(col, 'get a chance to', '/ɡet ə tʃæns tə/', '找到机会做某事', 'Did you get a chance to talk to him?', 'New');
  chunkCard(col, 'snowed under', '/snoʊd ˈʌn.dɚ/', '忙到喘不过气', 'I’ve been snowed under with work lately.', 'Hinted', 'Swiped');
  tx(col, '更早', { s: 12, w: 's', c: C.t4 });
  chunkCard(col, 'up to my ears', '/ʌp tə maɪ ɪrz/', '事情多到淹到耳朵', 'I’m up to my ears in emails.', 'Active');
  U(ph, 'Toast', { t: { label: '已删除', action: '撤销' }, x: 24, y: 716, hide: ['icon'] });
}
{
  const ph = slot(bd, 1, 'E2 · 语块详情', { g1: C.lime, a1: 0.18 });
  TB(ph, 'Back', { title: '' });
  tx(ph, 'snowed\nunder', { s: 48, w: 'b', serif: 1, lh: 52, ls: -2, x: 24, y: 110 });
  const r = box(ph, { dir: 'H', gap: 12, cross: 'CENTER', x: 24, y: 232 });
  U(r, 'Orb/State=Idle', { ic: { icon: ['speaker', C.bg] } }).rescale(0.6);
  tx(r, '/snoʊd ˈʌn.dɚ/', { s: 16, w: 'm', ls: 2, c: C.t2 });
  const col = box(ph, { dir: 'V', gap: 12, w: 320, x: 20, y: 300 });
  const m = box(col, { dir: 'H', gap: 10, cross: 'CENTER' });
  U(m, 'Mastery/Level=Hinted'); tx(m, '提示后用出 · 2 次', { s: 13, w: 'm', c: C.t2 });
  tx(col, '忙到喘不过气，像被大雪埋住', { s: 16, w: 'm', c: C.t2 });
  const src = card(col, { gap: 8, r: 22 });
  tx(src, 'Morning chat · 12 月 3 日', { s: 12, w: 's', c: C.t4 });
  tx(src, 'I’ve been snowed under with work lately, so I barely sleep.', { s: 15, w: 'm', wd: 'fill', lh: 22, hl: [['snowed under', C.lime, 's']] });
  const uses = card(col, { gap: 10, r: 22 });
  for (const [d, s, c] of [['12 月 3 日', '陪练说出', C.vio], ['12 月 5 日', '提示后用出', C.lav], ['12 月 7 日', '提示后用出', C.lav]]) { const u = box(uses, { dir: 'H', w: 'fill', gap: 10, cross: 'CENTER' }); dot(u, 8, c, { glow: 0.6 }); tx(u, d, { s: 13, w: 'm', c: C.t3 }).layoutGrow = 1; tx(u, s, { s: 13, w: 's', c }); }
  BTN(ph, '练这个 · 语块特训', { k: 'Coach', x: 24, y: 716 });
}
{
  const ph = slot(bd, 2, 'E3 · 盲测', { g1: C.pink, a1: 0.25 });
  TB(ph, 'Close', { title: '盲测 1 / 3' });
  const pr = box(ph, { dir: 'H', gap: 6, x: 24, y: 100 });
  [1, 0, 0].forEach(on => box(pr, { w: 100, h: 6, r: 3, fill: on ? C.pink : C.tx, fa: on ? 1 : 0.1 }));
  const sc = box(ph, { dir: 'V', gap: 14, w: 312, pad: 22, r: 28, fill: C.s1, stroke: C.vio, sa: 0.5, glow: [C.vio, 0.3, 28], x: 24, y: 136 });
  pill(sc, '场景', { h: 26, fill: C.vio, fa: 0.25, c: C.lav, ts: 12 });
  tx(sc, 'Your boss asks why you haven’t replied to any emails this week. What do you tell her?', { s: 18, w: 'm', wd: 'fill', lh: 27 });
  const hid = box(sc, { dir: 'H', gap: 6 });
  [52, 64].forEach(w => box(hid, { w, h: 22, r: 6, fill: C.pink, fa: 0.25 }));
  tx(ph, '提示', { s: 12, w: 's', c: C.t4, x: 24, y: 418 });
  const st = box(ph, { dir: 'H', gap: 8, x: 24, y: 442 });
  U(st, 'Scaffold/State=Used', { t: { label: '情境' } });
  U(st, 'Scaffold/State=Next', { t: { label: '首词' } });
  U(st, 'Scaffold/State=Locked', { t: { label: '完整' } });
  const hint = box(ph, { dir: 'H', gap: 10, pad: [12, 16], r: 18, fill: C.lav, fa: 0.1, cross: 'CENTER', x: 24, y: 500 });
  ic(hint, 'lightbulb', 18, C.lav); tx(hint, 'Too much work, like heavy snow…', { s: 14, w: 'm', c: C.lav });
  DK(ph, 'Idle');
}
{
  const ph = slot(bd, 3, 'E4 · 盲测结果', { g1: C.lime, a1: 0.25, a2: 0.2 });
  TB(ph, 'Close', { title: '盲测' });
  [[50, 140, C.lime, 10], [300, 150, C.pink, 12], [90, 290, C.lav, 8], [280, 280, C.amber, 9]].forEach(([x, y, c, d]) => dot(ph, d, c, { x, y, glow: 0.6 }));
  box(ph, { w: 16, h: 16, r: 4, fill: C.pink, x: 250, y: 120 }).rotation = 25;
  tx(ph, '2/3', { s: 96, w: 'x', c: C.lime, x: 92, y: 140, ls: -4 });
  tx(ph, '叫得出来', { s: 15, w: 's', c: C.t3, x: 148, y: 262 });
  const col = box(ph, { dir: 'V', gap: 10, w: 320, x: 20, y: 320 });
  U(col, 'ResultRow/Kind=Active', { t: { chunk: 'up to my ears', state: '主动用出' } });
  U(col, 'ResultRow/Kind=Hinted', { t: { chunk: 'snowed under', state: '提示后' } });
  U(col, 'ResultRow/Kind=Missed', { t: { chunk: 'get a chance to', state: '没用出' } });
  const ft = box(ph, { dir: 'H', w: 320, gap: 10, x: 20, y: 712 });
  BTN(ft, '再测一轮', { k: 'Secondary', icon: 'retry', grow: 1 });
  BTN(ft, '完成', { grow: 1 });
}
return { row: bd.id };
