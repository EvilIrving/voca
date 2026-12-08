// 夜光 · A 排：第一次打开。只在首装出现一次，之后冷启动直接落在空舞台。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'A · 入口', '第一次见面：先让人想开口，再谈账号', '首装先看见会动的圆钮和几张贴纸——你的话、发音分、新语块——一眼知道这里玩什么；接着二选一走官方托管或自带密钥，托管只要邮箱和 6 位验证码。', 0, 4);
function sticker(ph, label, o) { const s = pill(ph, label, Object.assign({ h: 36, ts: 14 }, o)); s.rotation = o.rot || 0; return s; }

{
  const ph = slot(bd, 0, 'A1 · 欢迎', { a1: 0.5, a2: 0.2 });
  tx(ph, 'Voca', { s: 22, w: 'x', x: 26, y: 58 });
  ring(ph, 300, C.lime, 1, { a: 0.1, x: 30, y: 170 });
  ring(ph, 230, C.lime, 1.5, { a: 0.18, x: 65, y: 205 });
  ring(ph, 160, C.vio, 2, { a: 0.5, x: 100, y: 240 });
  U(ph, 'Orb/State=Hold', { x: 128, y: 268 });
  sticker(ph, 'I slept badly', { fill: C.lime, c: C.bg, x: 20, y: 196, rot: 8 });
  sticker(ph, '发音 92', { fill: C.pink, c: C.bg, icon: 'sparkle', x: 236, y: 186, rot: -10 });
  sticker(ph, 'get a chance to', { fill: C.lav, c: C.bg, icon: 'add', x: 196, y: 420, rot: 6 });
  sticker(ph, '12 天', { fill: C.s2, c: C.tx, icon: 'fire', ic: C.amber, x: 34, y: 404, rot: -7 });
  tx(ph, 'Talk.\nMess up.\nGet better.', { s: 44, w: 'x', lh: 46, x: 26, y: 500, ls: -2, hl: [['Get better.', C.lime]] });
  const b = box(ph, { dir: 'V', gap: 10, w: 312, x: 24, y: 668 });
  BTN(b, '开始说话', { w: 'fill' });
  BTN(b, '登录', { k: 'Secondary', w: 'fill' }).fills = [];
}
{
  const ph = slot(bd, 1, 'A2 · 选服务');
  TB(ph, 'Back', { title: '' });
  tx(ph, '选择服务', { s: 32, w: 'b', x: 24, y: 110 });
  const col = box(ph, { dir: 'V', gap: 14, w: 312, x: 24, y: 180 });
  const opt = (on, k, name, rows, tag) => {
    const c = box(col, { dir: 'V', gap: 16, pad: 20, r: 28, w: 'fill', fill: on ? C.lime : C.s1, fa: on ? 0.08 : 1, stroke: on ? C.lime : C.tx, sa: on ? 0.9 : 0.07, sw: on ? 1.5 : 1, glow: on ? [C.lime, 0.2, 24] : undefined });
    const h = box(c, { dir: 'H', w: 'fill', gap: 12, cross: 'CENTER' });
    ib(h, k, { s: 48, is: 24, fill: on ? C.lime : C.s3, c: on ? C.bg : C.t2 });
    tx(h, name, { s: 20, w: 'b' }).layoutGrow = 1;
    U(h, on ? 'Check/State=On' : 'Check/State=Off');
    if (tag) pill(c, tag, { h: 28, fill: C.pink, c: C.bg, icon: 'gift', is: 14 });
    for (const [a, v] of rows) { const r = box(c, { dir: 'H', w: 'fill', main: 'SPACE_BETWEEN' }); tx(r, a, { s: 14, w: 'r', c: C.t3 }); tx(r, v, { s: 14, w: 's', c: C.t2 }); }
  };
  opt(1, 'cloud', '官方托管', [['登录', '邮箱'], ['计费', '1,000 Credits ≈ 90 分钟'], ['起步价', '¥0.90']], '送 200 Credits');
  opt(0, 'key', '自带密钥', [['服务', '识别 · 对话 · 合成 · 评测'], ['密钥', '本机加密'], ['中转', '无']]);
  BTN(ph, '继续', { x: 24, y: 708 });
}
{
  const ph = slot(bd, 2, 'A3 · 邮箱登录');
  TB(ph, 'Back', { title: '' });
  tx(ph, '登录', { s: 32, w: 'b', x: 24, y: 110 });
  const col = box(ph, { dir: 'V', gap: 14, w: 312, x: 24, y: 176 });
  U(col, 'Field/State=Focus', { t: { value: 'you@mail.com' } });
  const ag = box(col, { dir: 'H', gap: 10, cross: 'CENTER', w: 'fill' });
  U(ag, 'Check/State=On');
  tx(ag, '同意 用户协议 与 隐私政策', { s: 13, w: 'r', c: C.t3, hl: [['用户协议', C.lime, 'm'], ['隐私政策', C.lime, 'm']] });
  BTN(col, '发送验证码', { w: 'fill' });
  U(ph, 'Keyboard/Kind=Text', { x: 0, y: 522 });
}
{
  const ph = slot(bd, 3, 'A4 · 验证码');
  TB(ph, 'Back', { title: '' });
  tx(ph, '输入验证码', { s: 32, w: 'b', x: 24, y: 110 });
  tx(ph, 'you@mail.com', { s: 15, w: 'm', c: C.t3, x: 24, y: 158 });
  const g = box(ph, { dir: 'H', gap: 10, x: 24, y: 206 });
  ['4', '8', '2', '', '', ''].forEach((d, i) => U(g, d ? 'CodeCell/State=Filled' : i === 3 ? 'CodeCell/State=Focus' : 'CodeCell/State=Empty', d ? { t: { digit: d } } : {}));
  tx(ph, '重新发送 0:42', { s: 14, w: 'm', c: C.t3, x: 24, y: 292, hl: [['0:42', C.t2]] });
  U(ph, 'Keyboard/Kind=Number', { x: 0, y: 552 });
}
return { row: bd.id };
