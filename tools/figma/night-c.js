// 夜光 · C 排：一回合里的过场，以及会话与玩法的切换。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'C · 过场与切换', '等待也要有手感，出错只说一句', '转写时你的气泡先以青柠骨架占位，思考时陪练位置亮起三颗紫点；成绩芯片晚到一步，从气泡下沿弹出。错误只给一句和一个动作。会话记录从左上角拉出，开新会话时顺手挑玩法。', 2300, 6);

const lineR = par => box(par, { dir: 'H', w: 'fill', main: 'MAX' });
const base = ph => { const th = box(ph, { n: 'thread', dir: 'V', gap: 12, w: 320, x: 20, y: 104 }); U(th, 'Bubble/Role=Coach', { t: { text: 'Oh no, a barking dog at night is the worst! Did you get a chance to talk to your neighbor about it?' } }); return th; };
const you = (th, s) => U(lineR(th), 'Bubble/Role=You', { t: { text: s } });
const chat = ph => TB(ph, 'Chat', { title: 'Morning chat', sub: '自由对练 · 第 5 回合' });
const status = (ph, tone, a, b) => { const s = U(ph, 'StatusPill/Tone=' + tone, { t: { label: a, action: b } }); at(s, 180 - s.width / 2, 622); return s; };
const SAY = 'Not yet. I am afraid it will make things awkward between us.';

{ const ph = slot(bd, 0, 'C1 · 转写中'); chat(ph); const th = base(ph); U(lineR(th), 'Bubble/Role=You Pending'); status(ph, 'You', '正在转写', '取消'); DK(ph, 'Idle'); }
{
  const ph = slot(bd, 1, 'C2 · 思考中'); chat(ph); const th = base(ph); you(th, SAY);
  const r = box(th, { dir: 'H', w: 'fill', main: 'MAX', gap: 8 });
  U(r, 'ScoreChip/Kind=Sound', { t: { label: '发音 91' } });
  U(r, 'ScoreChip/Kind=Grammar', { t: { label: '语法 ✓' } }).opacity = 0.5;
  U(th, 'Bubble/Role=Typing');
  status(ph, 'Coach', '正在思考', '停止'); DK(ph, 'Idle');
}
{
  const ph = slot(bd, 2, 'C3 · 打字'); chat(ph); base(ph);
  const bar = box(ph, { n: 'compose', dir: 'H', w: 344, pad: [6, 6, 6, 18], gap: 10, r: 28, cross: 'CENTER', fill: C.s1, stroke: C.lime, sa: 0.5, x: 8, y: 450 });
  tx(bar, 'Honestly I think it has a lot to do with', { s: 16, w: 'm', wd: 236, lh: 22 });
  U(bar, 'Orb/State=Send').rescale(0.66);
  U(ph, 'Keyboard/Kind=Text', { x: 0, y: 522 });
}
{
  const ph = slot(bd, 3, 'C4 · 出错'); chat(ph); const th = base(ph); you(th, SAY);
  const r = box(th, { dir: 'H', w: 'fill', main: 'MAX', gap: 8 });
  U(r, 'ScoreChip/Kind=Retry', { t: { label: '重试评测' } });
  BTN(lineR(th), '重试回复', { k: 'Secondary', sz: 'M', icon: 'retry' });
  U(ph, 'Toast', { t: { label: '额度已用完', action: '充值' }, x: 24, y: 100 });
  DK(ph, 'Idle');
}
{
  const ph = slot(bd, 4, 'C5 · 会话记录'); chat(ph); base(ph); DK(ph, 'Idle');
  box(ph, { w: 360, h: 792, fill: '#000000', fa: 0.6, x: 0, y: 0 });
  const pn = box(ph, { n: 'panel', dir: 'V', w: 300, h: 792, pad: [52, 16, 24, 16], gap: 12, fill: C.bg, rs: [0, 32, 32, 0], stroke: C.tx, sa: 0.06, clip: true, x: 0, y: 0 });
  blob(pn, -120, -120, 260, C.vio, 0.3);
  const h = box(pn, { dir: 'H', w: 'fill', cross: 'CENTER' });
  tx(h, '会话', { s: 24, w: 'b', serif: 1 }).layoutGrow = 1;
  U(h, 'IconButton/Kind=Surface');
  BTN(pn, '新会话', { sz: 'M', icon: 'add', w: 'fill' });
  const grp = (g, rows) => {
    tx(pn, g, { s: 12, w: 's', c: C.t4 });
    for (const [k, c, n, d, sc, on] of rows) U(pn, 'SessionRow/State=' + (on ? 'On' : 'Off'), { t: Object.assign({ name: n, score: [String(sc), [[String(sc), sc >= 85 ? C.lime : sc >= 70 ? C.amber : C.red]]] }, d ? { meta: d } : {}), hide: d ? [] : ['meta'], ic: { icon: [k, c] }, fill: { tile: [c, 0.16] } });
  };
  grp('今天', [['chats', C.lime, 'Morning chat', '', 86, 1], ['target', C.lav, 'Snowed under', '语块特训', 79]]);
  grp('7 天内', [['flash', C.pink, '盲测 · 3 条', '盲测复习', 72], ['chats', C.lime, 'Weekend hiking', '', 88], ['ielts', C.lav, 'Part 2 · A place', '雅思迁移', 68]]);
  const f = box(pn, { dir: 'H', w: 268, gap: 8, main: 'MAX', cross: 'CENTER', x: 16, y: 724 });
  U(f, 'StatChip', { t: { label: '12 天' } });
  U(f, 'IconButton/Kind=Surface', { ic: { icon: ['settings', C.t2] } });
}
{
  const ph = slot(bd, 5, 'C6 · 新会话玩法'); TB(ph, 'Home');
  box(ph, { w: 360, h: 792, fill: '#000000', fa: 0.55, x: 0, y: 0 });
  const sh = box(ph, { n: 'sheet', dir: 'V', w: 360, h: 622, pad: [12, 16, 28, 16], gap: 6, rs: [32, 32, 0, 0], fill: C.s1, x: 0, y: 170 });
  U(sh, 'SheetHeader', { t: { title: '新会话' }, w: 'fill' });
  const ms = [['chats', C.lime, '自由对练', '不限时'], ['target', C.lav, '语块特训', '15 分钟', 1], ['flash', C.pink, '盲测复习', '3 条'], ['scan', C.amber, '诊断提炼', '5 分钟'], ['ielts', C.lav, '雅思迁移', 'Part 1–3'], ['clip', C.pink, '台词半句', '贴台词']];
  for (const [k, c, n, d, on] of ms) {
    U(sh, 'ModeRow/State=' + (on ? 'On' : 'Off'), { t: { name: n, meta: d }, ic: { icon: [k, c] }, fill: { tile: [c, 0.16] }, w: 'fill' });
    if (on) {
      const cs = box(sh, { dir: 'H', w: 'fill', gap: 6, wrap: 6, pad: [0, 12, 6, 12] });
      [['snowed under', 1], ['get a chance to', 1], ['up to my ears', 1], ['it has a lot to do with', 0]].forEach(([w, s]) => pill(cs, w, { h: 30, ts: 13, fill: s ? C.lav : C.s3, fa: s ? 0.18 : 1, c: s ? C.lav : C.t3, icon: s ? 'check' : 'add', is: 13 }));
    }
  }
  BTN(ph, '开始 · 15 分钟', { k: 'Coach', x: 24, y: 716 });
}
return { row: bd.id };
