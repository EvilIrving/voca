// 夜光 · F 排：我、按量与自动续购、连续订阅、支付成功、设置。账号与密钥都退到这里，舞台上只留说话。
const PG = stage('22 · 夜光 · 界面');
await figma.setCurrentPageAsync(PG);
const bd = row(PG, 'F · 我与设置', '进度是看得见的夜景，额度一眼算得清分钟', '「我」把连续天数、热力格、回合与掌握语块摆成一面墙，额度直接折成可练的分钟；充值与订阅在同一处切按量包、低余额自动续购与连续月卡。设置里托管与自带密钥二选一，四组服务各占一行，点进去换供应商与模型。', 5750, 7);
const frames = [];

{
  const ph = slot(bd, 0, 'F1 · 我', { g1: C.amber, a1: 0.22 });
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '' });
  const h = box(ph, { dir: 'H', gap: 10, cross: 'CENTER', x: 24, y: 100 });
  ic(h, 'fire', 44, C.amber);
  tx(h, '12', { s: 64, w: 'x', ls: -3 });
  tx(h, '天', { s: 18, w: 'b', c: C.t3 });
  const hm = box(ph, { n: 'heat', w: 312, h: 96, x: 24, y: 196 });
  const lv = [C.tx, C.lime, C.lime, C.lime, C.lime], la = [0.06, 0.25, 0.5, 0.75, 1];
  for (let c = 0; c < 26; c++) for (let r = 0; r < 7; r++) { const v = (c * 7 + r) % 11 < 3 ? 0 : ((c * 3 + r * 5) % 5); const k = c > 20 && v === 0 ? 2 : v; box(hm, { w: 9, h: 9, r: 2.5, fill: lv[k], fa: la[k], x: c * 12, y: r * 13 }); }
  const g = box(ph, { dir: 'H', gap: 10, wrap: 10, w: 312, x: 24, y: 304 });
  for (const [v, l, c] of [['14.2', '小时', C.tx], ['386', '回合', C.tx], ['84', '平均发音', C.pink], ['27', '主动语块', C.lime]]) {
    const t = box(g, { dir: 'V', w: 151, gap: 2, pad: [14, 16], r: 22, fill: C.s1 });
    tx(t, v, { s: 28, w: 'x', c }); tx(t, l, { s: 12, w: 'm', c: C.t3 });
  }
  const cr = box(ph, { dir: 'V', w: 312, pad: [16, 16, 16, 18], gap: 10, r: 24, fill: C.lime, fa: 0.08, stroke: C.lime, sa: 0.4, x: 24, y: 500 });
  const ct = box(cr, { dir: 'H', w: 'fill', gap: 10, cross: 'CENTER' });
  const cl = box(ct, { dir: 'V', gap: 2 }); cl.layoutGrow = 1;
  tx(cl, '1,280', { s: 26, lh: 32, w: 'x', c: C.lime }); tx(cl, 'Credits · ≈ 115 分钟', { s: 12, lh: 17, w: 'm', c: C.t3 });
  BTN(ct, '充值', { sz: 'M' });
  const cp = box(cr, { dir: 'H', gap: 8, cross: 'CENTER' });
  pill(cp, '轻练月卡 · 01/09 续费', { h: 24, px: 10, fill: C.s2, c: C.lime, ts: 11, tw: 'b' });
  pill(cp, '≤ 100 续 ¥9', { h: 24, px: 10, fill: C.s2, c: C.lav, ts: 11, tw: 'b' });
  const ls = box(ph, { dir: 'V', w: 320, x: 20, y: 632 });
  U(ls, 'SettingRow/Kind=Nav', { t: { label: '设置' }, ic: { icon: ['settings', C.t2] } });
  U(ls, 'SettingRow/Kind=Value', { t: { label: '全局记忆', value: '今天 03:12' } });
}
{
  const ph = slot(bd, 1, 'F2 · 按量与自动续购');
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '充值与订阅' });
  tx(ph, '1,280', { s: 42, lh: 46, w: 'x', c: C.lime, x: 24, y: 94, ls: -2 });
  tx(ph, 'Credits · ≈ 115 分钟', { s: 13, lh: 18, w: 'm', c: C.t3, x: 26, y: 142 });
  const col = box(ph, { dir: 'V', gap: 7, w: 320, x: 20, y: 168 });
  U(col, 'Segmented/Active=Left', { t: { left: '按量充值', right: '连续订阅' }, w: 'fill' });
  U(col, 'PackCard/State=Off', { t: { name: '体验口语', credits: '150 Credits · ≈ 13 分钟', price: '¥0.90', tag: '尝鲜' } });
  U(col, 'PackCard/State=On', { t: { name: '基础口语', credits: '1,000 Credits · ≈ 90 分钟', price: '¥10' }, hide: ['pill/9 折'] });
  U(col, 'PackCard/State=Off', { t: { name: '进阶口语', credits: '3,000 Credits · ≈ 4.5 小时', price: '¥27', tag: '9 折' } });
  U(col, 'PackCard/State=Off', { t: { name: '畅学口语', credits: '10,000 Credits · ≈ 15 小时', price: '¥85', tag: '85 折' } });
  const ar = box(col, { dir: 'V', w: 'fill', pad: [11, 14], gap: 6, r: 22, fill: C.s1, stroke: C.tx, sa: 0.07 });
  const ah = box(ar, { dir: 'H', w: 'fill', gap: 8, cross: 'CENTER' });
  const al = box(ah, { dir: 'H', gap: 8, cross: 'CENTER' }); al.layoutGrow = 1;
  tx(al, '余额自动续购', { s: 14, lh: 19, w: 'b' });
  pill(al, '已开启', { h: 20, px: 8, fill: C.lime, fa: 0.16, c: C.lime, ts: 11, tw: 'b' });
  tx(ah, '调整', { s: 12, lh: 17, w: 's', c: C.lime });
  tx(ar, '≤ 100 Credits · 自动续 ¥9 (1,000)', { s: 11, lh: 15, w: 'm', c: C.t3 });
  const ch = box(ar, { dir: 'H', gap: 6, cross: 'CENTER' });
  pill(ch, '≤ 50', { h: 22, px: 8, fill: C.s2, c: C.t2, stroke: C.tx, sa: 0.08, ts: 10, tw: 'm' });
  pill(ch, '≤ 100', { h: 22, px: 8, fill: C.lime, c: C.bg, ts: 10, tw: 'b' });
  box(ch, { w: 1, h: 12, fill: C.tx, fa: 0.12 });
  pill(ch, '¥9 · 1,000', { h: 22, px: 8, fill: C.lime, c: C.bg, ts: 10, tw: 'b' });
  pill(ch, '¥26 · 3,000', { h: 22, px: 8, fill: C.s2, c: C.t2, stroke: C.tx, sa: 0.08, ts: 10, tw: 'm' });
  const rc = box(col, { dir: 'H', w: 'fill', h: 34, gap: 8, main: 'CENTER', cross: 'CENTER' });
  ic(rc, 'gift', 16, C.t2); tx(rc, '兑换码', { s: 13, w: 's', c: C.t2 });
  BTN(ph, '支付宝支付 ¥10', { x: 24, y: 716 });
}
{
  const ph = slot(bd, 2, 'F2b · 连续订阅');
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '充值与订阅' });
  tx(ph, '1,280', { s: 42, lh: 46, w: 'x', c: C.lime, x: 24, y: 94, ls: -2 });
  const sub = box(ph, { dir: 'H', gap: 10, cross: 'CENTER', x: 26, y: 142 });
  tx(sub, 'Credits · ≈ 115 分钟', { s: 13, lh: 18, w: 'm', c: C.t3 });
  tx(sub, '月卡 1,200 · 永久 80', { s: 12, lh: 18, w: 'm', c: C.t4 });
  const col = box(ph, { dir: 'V', gap: 10, w: 320, x: 20, y: 168 });
  U(col, 'Segmented/Active=Right', { t: { left: '按量充值', right: '连续订阅' }, w: 'fill' });
  const sc = box(col, { dir: 'V', w: 'fill', pad: [14, 18], gap: 10, r: 24, fill: C.lime, fa: 0.08, stroke: C.lime, sa: 0.55, sw: 1.2 });
  const sh1 = box(sc, { dir: 'H', w: 'fill', gap: 8, cross: 'CENTER' });
  tx(sh1, '轻练月卡', { s: 17, lh: 22, w: 'b' }).layoutGrow = 1;
  pill(sh1, '生效中', { h: 24, px: 10, fill: C.lime, fa: 0.16, c: C.lime, ts: 11, tw: 'b' });
  const tr = box(sc, { dir: 'H', w: 'fill', h: 6, r: 3, fill: C.s2, clip: true });
  box(tr, { w: 'fill', h: 6, r: 3, fill: C.lime });
  const sh2 = box(sc, { dir: 'H', w: 'fill', gap: 8, cross: 'CENTER' });
  tx(sh2, '1,200 / 1,200 · 01/09 续费', { s: 12, lh: 17, w: 'm', c: C.t3 }).layoutGrow = 1;
  tx(sh2, '到期取消', { s: 13, lh: 18, w: 's', c: C.t3 });
  for (const [st, name, credits, price, tag, tagFill] of [
    ['Off', '轻练月卡', '1,200 Credits/月 · ≈ 108 分钟', '¥9.9/月', '当前', C.lime],
    ['On', '高频月卡', '3,200 Credits/月 · ≈ 4.8 小时', '¥24.9/月', '78 折', undefined],
    ['Off', '畅练月卡', '10,000 Credits/月 · ≈ 15 小时', '¥75/月', '75 折', undefined],
  ]) {
    const pc = U(col, 'PackCard/State=' + st, { t: { name, credits, price, tag }, fill: tagFill ? { 'pill/9 折': [tagFill] } : undefined });
    const pr = pc.findOne(x => x.type === 'TEXT' && x.name === 'price');
    if (pr) { pr.fontSize = 18; pr.lineHeight = { unit: 'PIXELS', value: 24 }; }
  }
  BTN(ph, '升级至高频月卡 · ¥24.9/月', { x: 24, y: 716 });
}
{
  const ph = slot(bd, 3, 'F3 · 支付成功', { g1: C.lime, a1: 0.3, a2: 0.25 });
  frames.push({ name: ph.name, id: ph.id });
  [[50, 200, C.lime, 12], [300, 180, C.pink, 10], [80, 420, C.lav, 9], [290, 430, C.amber, 11], [180, 150, C.lime, 7]].forEach(([x, y, c, d]) => dot(ph, d, c, { x, y, glow: 0.6 }));
  box(ph, { w: 18, h: 18, r: 4, fill: C.lav, x: 110, y: 170 }).rotation = 30;
  U(ph, 'IconButton/Kind=Solid', { ic: { icon: ['check', C.bg] }, x: 160, y: 236 });
  const hero = tx(ph, '+1,200', { s: 64, lh: 72, w: 'x', c: C.lime, x: 0, y: 300, al: 'CENTER', ls: -2 });
  hero.x = Math.round((360 - hero.width) / 2);
  const sub = tx(ph, '轻练月卡', { s: 16, w: 's', c: C.t3, x: 0, y: 380 });
  sub.x = Math.round((360 - sub.width) / 2);
  const b = box(ph, { dir: 'H', gap: 8, pad: [10, 16], r: 20, fill: C.s1, cross: 'CENTER', x: 0, y: 428 });
  tx(b, '余额', { s: 13, w: 'm', c: C.t3 }); tx(b, '1,280 · ≈ 115 分钟', { s: 13, w: 's' });
  b.x = Math.round((360 - b.width) / 2);
  BTN(ph, '回去说话', { icon: 'mic', x: 24, y: 716 });
}
{
  const ph = slot(bd, 4, 'F4 · 设置');
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '设置' });
  const col = box(ph, { dir: 'V', gap: 10, w: 320, x: 20, y: 100 });
  const ac = card(col, { gap: 12, r: 24 });
  const ah = box(ac, { dir: 'H', w: 'fill', cross: 'CENTER', gap: 10 });
  tx(ah, 'you@mail.com', { s: 15, w: 's' }).layoutGrow = 1;
  tx(ah, '1,280', { s: 15, w: 'b', c: C.lime });
  U(ac, 'Segmented/Active=Right', { t: { left: '官方托管', right: '自带密钥' }, w: 'fill' });
  tx(col, '服务', { s: 12, w: 's', c: C.t4 });
  const sv = card(col, { gap: 0, pad: [4, 0], r: 24 });
  for (const [k, g, v, ok] of [['mic', '语音识别', '千问 · asr-flash', 1], ['brain', '对话与分析', 'DeepSeek · deepseek-flash', 1], ['speaker', '语音合成', '豆包 · Lisa', 1], ['sparkle', '发音评测', '未选择', 0]])
    U(sv, 'ProviderRow/State=' + (ok ? 'Ready' : 'Empty'), { t: { group: g, value: v }, ic: { icon: [k, ok ? C.lime : C.t3] }, w: 'fill' });
  tx(col, '陪练', { s: 12, w: 's', c: C.t4 });
  const cp = card(col, { gap: 0, pad: [4, 0], r: 24 });
  U(cp, 'SettingRow/Kind=Nav', { t: { label: '系统提示词' }, ic: { icon: ['chats', C.t2] }, w: 'fill' });
  U(cp, 'SettingRow/Kind=Value', { t: { label: '全局记忆', value: '今天 03:12' }, w: 'fill' });
}
{
  const ph = slot(bd, 5, 'F5 · 对话与分析');
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '对话与分析' });
  const col = box(ph, { dir: 'V', gap: 14, w: 320, x: 20, y: 100 });
  const pv = box(col, { dir: 'H', gap: 8, wrap: 8, w: 'fill' });
  ['DeepSeek', '千问', 'Gemini', 'OpenAI', 'Kimi', 'GLM', '自定义'].forEach((n, i) => pill(pv, n, { h: 36, fill: i === 0 ? C.lime : C.s1, c: i === 0 ? C.bg : C.t2, stroke: i === 0 ? undefined : C.tx, sa: 0.08, icon: i === 0 ? 'check' : undefined, is: 14 }));
  U(col, 'Field/State=Idle', { t: { value: ['sk-••••••••3f9a', [['sk-••••••••3f9a', C.tx]]] }, ic: { icon: ['key', C.t3] }, w: 'fill' });
  tx(col, '模型', { s: 12, w: 's', c: C.t4 });
  const ml = card(col, { gap: 4, pad: 6, r: 24 });
  for (const [id, meta, on] of [['deepseek-flash', '1M · 输出 8K · 2026-10', 1], ['deepseek-chat', '128K · 输出 8K · 2026-06'], ['deepseek-reasoner', '128K · 输出 64K · 2026-05']]) {
    const r = box(ml, { dir: 'H', w: 'fill', h: 56, pad: [0, 12], gap: 10, r: 18, cross: 'CENTER', fill: on ? C.lime : undefined, fa: 0.1 });
    const m = box(r, { dir: 'V', gap: 2 }); m.layoutGrow = 1;
    tx(m, id, { s: 14, mono: 1, w: 'm', c: on ? C.lime : C.tx }); tx(m, meta, { s: 11, w: 'm', c: C.t3 });
    if (on) ic(r, 'check', 18, C.lime);
  }
  const ft = box(ph, { dir: 'H', w: 320, gap: 10, x: 20, y: 712 });
  BTN(ft, '测试连接', { k: 'Secondary', icon: 'plug', grow: 1 });
  BTN(ft, '保存', { grow: 1 });
}
{
  const ph = slot(bd, 6, 'F6 · 全局记忆');
  frames.push({ name: ph.name, id: ph.id });
  TB(ph, 'Back', { title: '全局记忆' });
  tx(ph, '今天 03:12', { s: 12, w: 'm', c: C.t3, x: 24, y: 96 });
  const ed = box(ph, { dir: 'V', w: 320, h: 330, pad: 18, r: 24, fill: C.s1, stroke: C.lime, sa: 0.5, x: 20, y: 124 });
  tx(ed, '水平：能连续说 3–4 句，常用时态偶尔混用。\n弱项：过去式、所属格 ’s、介词 in / on。\n易错音：/ð/ /θ/ /v/，neighbor 的 ɚ。\n在练：snowed under · get a chance to · up to my ears\n兴趣：徒步、咖啡、远程工作', { s: 15, w: 'r', wd: 'fill', lh: 26, c: C.t2, hl: [['snowed under · get a chance to · up to my ears', C.lime, 'm']] });
  const ft = box(ph, { dir: 'H', w: 320, gap: 10, x: 20, y: 466 });
  BTN(ft, '恢复默认', { k: 'Secondary', sz: 'M', grow: 1 });
  BTN(ft, '保存', { sz: 'M', grow: 1 });
  U(ph, 'Keyboard/Kind=Text', { x: 0, y: 522 });
}
return { row: bd.id, frames };
