// 夜光 · B 排：对话与语音输入。一颗圆钮三种用法：按住说短句、点一下免手持说长段、转文字先看再发。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'B · 对话与语音', '一回合 = 说一句、听一句、拿一份成绩', '圆钮按住就说、松手就发；想说长段就点一下进入免手持，最长 5 分钟，外圈进度环替你看时间，再点一下发送。说完想先看看，就转文字，轻触任意词改字再发。回合成绩骑在你的气泡下沿，重述卡就地展开。', 1150, 6);

const lineR = par => box(par, { dir: 'H', w: 'fill', main: 'MAX' });
const coach = (th, s, o) => U(th, 'Bubble/Role=' + (o && o.live ? 'Coach Live' : 'Coach'), { t: { text: [s, o && o.hl] } });
const you = (th, s) => U(lineR(th), 'Bubble/Role=You', { t: { text: s } });
function thread(ph) {
  const th = box(ph, { n: 'thread', dir: 'V', gap: 12, w: 320, x: 20, y: 104 });
  coach(th, 'Morning! How did you sleep last night? Ready for a new week?');
  you(th, 'I sleep not so good, my neighbor dog is barking all night.');
  const r = box(th, { dir: 'H', w: 'fill', main: 'MAX', gap: 8 });
  U(r, 'ScoreChip/Kind=Sound', { t: { label: '发音 86' } });
  U(r, 'ScoreChip/Kind=Grammar', { t: { label: '语法 2 处' } });
  U(lineR(th), 'Recast');
  return th;
}
const chat = (ph, n) => TB(ph, 'Chat', { title: 'Morning chat', sub: '自由对练 · 第 ' + n + ' 回合' });
const dim = (ph, a) => box(ph, { n: 'dim', w: 360, h: 792, fill: C.bg, fa: a, x: 0, y: 0 });

// B1 空舞台：零步直达仍成立，按住圆钮就是自由对练；玩法卡横滑给想换花样的人
{
  const ph = slot(bd, 0, 'B1 · 空舞台');
  TB(ph, 'Home');
  tx(ph, 'Voca', { s: 64, w: 'x', x: 24, y: 128, ls: -3 });
  dot(ph, 14, C.lime, { x: 182, y: 178, glow: 0.8 });
  tx(ph, 'Speak freely.', { s: 22, w: 'm', c: C.t2, x: 26, y: 210 });
  const st = box(ph, { dir: 'H', gap: 8, x: 24, y: 262 });
  U(st, 'StatChip', { t: { label: '12 天' } });
  U(st, 'StatChip', { t: { label: '18 分钟' }, ic: { icon: ['timer', C.t2] } });
  U(st, 'StatChip', { t: { label: '待复习 3' }, ic: { icon: ['flash', C.pink] } });
  tx(ph, '玩法', { s: 13, w: 's', c: C.t3, x: 24, y: 360 });
  const deck = box(ph, { n: 'modes', dir: 'H', gap: 12, x: 24, y: 388 });
  U(deck, 'ModeCard/State=On', { t: { name: '自由对练', meta: '不限时' } });
  for (const [n, d, k, c] of [['语块特训', '15 分钟', 'target', C.lav], ['盲测复习', '3 条', 'flash', C.pink], ['诊断提炼', '5 分钟', 'scan', C.amber]])
    U(deck, 'ModeCard/State=Off', { t: { name: n, meta: d }, ic: { icon: [k, c] }, fill: { tile: [c, 0.16] } });
  pill(ph, '按住说话 · 点一下长说', { h: 30, fill: C.s2, c: C.t2, ts: 12, x: 98, y: 636 });
  DK(ph, 'Idle');
}
// B2 对话中：陪练出声，紫光描边随声音明灭；读过的词亮起，当前词青柠下划线
{
  const ph = slot(bd, 1, 'B2 · 对话中');
  chat(ph, 4);
  const th = thread(ph);
  coach(th, 'Oh no, a barking dog at night is the worst! Did you get a chance to talk to your neighbor about it?', { live: 1, hl: [[' to talk to your neighbor about it?', C.t4], ['chance', C.lime, 's', 1]] });
  const ar = box(th, { dir: 'H', gap: 10, cross: 'CENTER' });
  U(ar, 'ActionBar/State=Reading');
  U(ar, 'ScoreChip/Kind=Chunk', { t: { label: 'get a chance to' } });
  DK(ph, 'Idle');
}
// B3 按住说：一两句的快速回合，手指不离开圆钮；滑出圆钮再松手即作废
{
  const ph = slot(bd, 2, 'B3 · 按住说', { a2: 0.22 });
  chat(ph, 5); thread(ph); dim(ph, 0.8);
  U(ph, 'RecMeter', { t: { time: '0:07', state: '按住说' }, x: 20, y: 250 });
  ring(ph, 220, C.lime, 1, { a: 0.12, x: 70, y: 590 });
  ring(ph, 160, C.lime, 2, { a: 0.25, x: 100, y: 620 });
  U(ph, 'Orb/State=Hold', { x: 128, y: 648 });
  pill(ph, '滑出取消', { h: 30, fill: C.s2, c: C.t3, ts: 12, icon: 'dismiss', is: 14, x: 134, y: 548 });
}
// B4 免手持：点一下就进来，不用一直按着；外圈进度环是 5 分钟上限
{
  const ph = slot(bd, 3, 'B4 · 免手持长说', { a2: 0.22 });
  chat(ph, 5); thread(ph); dim(ph, 0.8);
  U(ph, 'RecMeter', { t: { time: '2:41', state: '免手持' }, x: 20, y: 250 });
  DK(ph, 'Free');
}
// B5 暂停试听：先听一遍自己，时间轴可拖；继续、转文字、发送、删除都在坞上
{
  const ph = slot(bd, 4, 'B5 · 暂停试听');
  chat(ph, 5); thread(ph); dim(ph, 0.6);
  U(ph, 'Timeline', { x: 30, y: 612 });
  DK(ph, 'Paused');
}
// B6 转文字草稿：唯一允许改字的地方，轻触词进入编辑，改完仍由你点发送
{
  const ph = slot(bd, 5, 'B6 · 转文字草稿');
  chat(ph, 5);
  const th = box(ph, { n: 'thread', dir: 'V', gap: 12, w: 320, x: 20, y: 104 });
  coach(th, 'Oh no, a barking dog at night is the worst! Did you get a chance to talk to your neighbor about it?');
  dim(ph, 0.5);
  const card = box(ph, { n: 'draft', dir: 'V', w: 336, pad: 18, gap: 14, r: 28, fill: C.s1, stroke: C.lav, sa: 0.5, glow: [C.vio, 0.3, 28], x: 12, y: 250 });
  const h = box(card, { dir: 'H', w: 'fill', gap: 8, cross: 'CENTER' });
  pill(h, '转文字', { h: 26, fill: C.lav, fa: 0.16, c: C.lav, icon: 'edit', is: 13, ts: 12 });
  tx(h, '2:41', { s: 12, mono: 1, c: C.t3 }).layoutGrow = 1;
  ib(h, 'play', { s: 32, is: 16, fill: C.s3, c: C.t2 });
  tx(card, 'Not yet. I am afraid it will make things awkward between us, because we only moved in last month and I barely know his name.', { s: 17, w: 'm', wd: 'fill', lh: 26, hl: [['barely', C.lav, 's', 1]] });
  const ac = box(card, { dir: 'H', w: 'fill', gap: 10, cross: 'CENTER' });
  ib(ac, 'delete', { s: 44, is: 20, fill: C.red, fa: 0.14, c: C.red });
  ib(ac, 'mic', { s: 44, is: 20, fill: C.s3, c: C.t2 });
  box(ac, { w: 10, h: 10 }).layoutGrow = 1;
  U(ac, 'Orb/State=Send').rescale(0.74);
  U(ph, 'Keyboard/Kind=Text', { x: 0, y: 522 });
}
return { row: bd.id };
