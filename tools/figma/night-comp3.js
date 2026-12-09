// 夜光 · 组件 3：语块、盲测、额度与设置。
const PG = stage('21 · 夜光 · 组件');
await figma.setCurrentPageAsync(PG);
CX = 3000; CY = 560; wipeLabels(PG, CX);

// 掌握度三格：待激活亮 1 格，提示后用出亮 2 格，主动用出 3 格全亮
const mast = n => pg => { const f = box(pg, { dir: 'H', gap: 3 }); for (let i = 0; i < 3; i++) box(f, { w: 14, h: 6, r: 3, fill: i < n ? C.lime : C.tx, fa: i < n ? 1 : 0.12 }); return f; };
makeSet(PG, 'Mastery', [['Level=New', mast(1)], ['Level=Hinted', mast(2)], ['Level=Active', mast(3)]], '语块掌握度：待激活 · 提示后用出 · 主动用出');

const chunk = st => pg => {
  const outer = box(pg, { w: 320, h: 132, r: 24, clip: true, fill: st === 'Swiped' ? C.red : undefined });
  if (st === 'Swiped') { const d = box(outer, { dir: 'V', w: 80, h: 132, main: 'CENTER', cross: 'CENTER', gap: 4, x: 240, y: 0 }); ic(d, 'delete', 22, C.bg); tx(d, '删除', { s: 12, w: 's', c: C.bg }); }
  const c = box(outer, { dir: 'V', w: 320, h: 132, pad: [14, 16], gap: 6, r: 24, fill: C.s1, stroke: C.tx, sa: 0.06, x: st === 'Swiped' ? -80 : 0, y: 0 });
  const h = box(c, { dir: 'H', w: 'fill', gap: 8, cross: 'CENTER' });
  const w = tx(h, 'snowed under', { s: 20, w: 's', serif: 1, n: 'chunk' });
  const ip = tx(h, '/snoʊd ˈʌn.dɚ/', { s: 12, w: 'r', ls: 2, c: C.t3, n: 'ipa' }); ip.layoutGrow = 1; ip.textAutoResize = 'HEIGHT'; ip.maxLines = 1; ip.textTruncation = 'ENDING';
  ib(h, 'speaker', { s: 32, is: 16, fill: C.s3, c: C.t2 }).name = 'play';
  tx(c, '忙到喘不过气', { s: 13, w: 'r', c: C.t2, n: 'cn' });
  tx(c, 'I’ve been snowed under with work lately.', { s: 14, w: 'r', c: C.t3, wd: 'fill', n: 'eg', hl: [['snowed under', C.lime, 'm']] });
  const m = COMP['Mastery/Level=Hinted'].createInstance(); c.appendChild(m);
  return outer;
};
makeSet(PG, 'ChunkCard', [['State=Default', chunk('Default')], ['State=Swiped', chunk('Swiped')]], '语块卡：词形与音标、朗读、中文、例句（目标青柠）、掌握度；左滑露出删除');

const step = st => pg => {
  const used = st === 'Used', next = st === 'Next';
  const f = box(pg, { dir: 'H', h: 40, pad: [0, 14], gap: 8, r: 20, cross: 'CENTER', fill: used ? C.lav : C.s2, fa: used ? 0.16 : 1, stroke: next ? C.lav : undefined, sa: 0.6, op: st === 'Locked' ? 0.4 : 1 });
  ic(f, used ? 'check' : st === 'Locked' ? 'lock' : 'lightbulb', 16, used || next ? C.lav : C.t3);
  tx(f, '情境', { s: 13, w: 's', c: used || next ? C.lav : C.t3, n: 'label' });
  return f;
};
makeSet(PG, 'Scaffold', [['State=Used', step('Used')], ['State=Next', step('Next')], ['State=Locked', step('Locked')]], '盲测三阶提示：情境 → 首词 → 完整');

const res = k => pg => {
  const m = { Active: [C.lime, '主动用出'], Hinted: [C.lav, '提示后'], Missed: [C.pink, '没用出'] }[k];
  const r = box(pg, { dir: 'H', w: 320, h: 64, pad: [0, 16], gap: 12, r: 20, cross: 'CENTER', fill: C.s1 });
  dot(r, 10, m[0], { glow: 0.8 });
  tx(r, 'get a chance to', { s: 16, w: 's', n: 'chunk' }).layoutGrow = 1;
  pill(r, m[1], { h: 28, fill: m[0], fa: 0.16, c: m[0], tn: 'state' });
  return r;
};
makeSet(PG, 'ResultRow', [['Kind=Active', res('Active')], ['Kind=Hinted', res('Hinted')], ['Kind=Missed', res('Missed')]], '盲测结算行');

const pack = st => pg => {
  const on = st === 'On';
  const f = box(pg, { dir: 'H', w: 320, pad: [16, 18], gap: 12, r: 24, cross: 'CENTER', fill: on ? C.lime : C.s1, fa: on ? 0.08 : 1, stroke: on ? C.lime : C.tx, sa: on ? 0.9 : 0.07, sw: on ? 1.5 : 1, glow: on ? [C.lime, 0.2, 20] : undefined });
  const l = box(f, { dir: 'V', gap: 4, grow: 1 }); l.layoutGrow = 1;
  const t = box(l, { dir: 'H', gap: 8, cross: 'CENTER' });
  tx(t, '基础口语', { s: 16, w: 'b', n: 'name' });
  pill(t, '9 折', { h: 22, fill: C.pink, c: C.bg, ts: 11, tn: 'tag' });
  tx(l, '1,000 Credits · ≈ 90 分钟', { s: 13, w: 'r', c: C.t3, n: 'credits' });
  tx(f, '¥10', { s: 22, w: 'b', ls: -1, c: on ? C.lime : C.tx, n: 'price' });
  return f;
};
makeSet(PG, 'PackCard', [['State=On', pack('On')], ['State=Off', pack('Off')]], '额度包；tag 层可隐藏');

const srow = k => pg => {
  const r = box(pg, { dir: 'H', w: 320, h: 56, pad: [0, 14], gap: 12, cross: 'CENTER' });
  ib(r, 'brain', { s: 36, is: 18, fill: k === 'Danger' ? C.red : C.s3, fa: k === 'Danger' ? 0.16 : 1, c: k === 'Danger' ? C.red : C.t2 }).name = 'tile';
  tx(r, k === 'Danger' ? '删除账号' : '全局记忆', { s: 15, w: 'm', c: k === 'Danger' ? C.red : C.tx, n: 'label' }).layoutGrow = 1;
  if (k === 'Value') tx(r, '今天 03:12', { s: 13, w: 'm', c: C.t3, n: 'value' });
  if (k === 'Status') { const s = box(r, { dir: 'H', gap: 6, cross: 'CENTER' }); dot(s, 6, C.lime, { glow: 0.8 }); tx(s, '已配置', { s: 12, w: 'm', c: C.t3, n: 'value' }); }
  if (k !== 'Danger') ic(r, 'chevR', 18, C.t4);
  return r;
};
makeSet(PG, 'SettingRow', ['Nav', 'Value', 'Status', 'Danger'].map(k => ['Kind=' + k, srow(k)]), '设置分组行');

const prov = st => pg => {
  const on = st === 'Ready';
  const r = box(pg, { dir: 'H', w: 320, h: 64, pad: [0, 14], gap: 12, cross: 'CENTER' });
  ib(r, 'mic', { s: 40, is: 20, fill: on ? C.lime : C.s3, fa: on ? 0.14 : 1, c: on ? C.lime : C.t3 }).name = 'tile';
  const m = box(r, { dir: 'V', gap: 2, grow: 1 }); m.layoutGrow = 1;
  tx(m, '语音识别', { s: 15, w: 's', n: 'group' });
  tx(m, '千问 · qwen-audio-3.1-asr-flash', { s: 12, mono: 1, c: C.t3, n: 'value' });
  const s = box(r, { dir: 'H', gap: 6, cross: 'CENTER' }); dot(s, 6, on ? C.lime : C.t4, { glow: on ? 0.8 : 0 }); tx(s, on ? '已配置' : '未配置', { s: 12, w: 'm', c: C.t3, n: 'state' });
  return r;
};
makeSet(PG, 'ProviderRow', [['State=Ready', prov('Ready')], ['State=Empty', prov('Empty')]], '四组服务：识别 · 对话与分析 · 合成 · 评测');

const sw = on => pg => { const f = box(pg, { w: 48, h: 28, r: 14, fill: on ? C.lime : C.s3 }); dot(f, 22, on ? C.bg : C.t3, { x: on ? 23 : 3, y: 3 }); return f; };
makeSet(PG, 'Switch', [['State=On', sw(1)], ['State=Off', sw(0)]]);

makeSet(PG, 'Keyboard', [['Kind=Text', pg => kbd(pg, 0)], ['Kind=Number', pg => kbd(pg, 1)]], '系统键盘占位');
function kbd(pg, num) {
  const k = box(pg, { dir: 'V', w: 360, h: num ? 240 : 270, pad: [10, 6], gap: 10, fill: '#1A1922' });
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
return { y: CY };
