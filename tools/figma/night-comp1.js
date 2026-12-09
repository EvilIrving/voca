// 夜光 · 组件 1：对话核心。圆钮、语音坞、气泡、成绩芯片、顶栏这些每屏都要用的件。
const PG = stage('21 · 夜光 · 组件');
await figma.setCurrentPageAsync(PG);
CX = 0; CY = 560; wipeLabels(PG, CX);

makeSet(PG, 'Badge', [['Badge', pg => { const b = box(pg, { dir: 'H', h: 18, pad: [0, 5], r: 9, main: 'CENTER', cross: 'CENTER', fill: C.pink }); b.minWidth = 18; tx(b, '3', { s: 11, w: 'b', c: C.bg, n: 'count' }); return b; }]], '语块牌堆上的今日新增数');

const orb = (st) => pg => {
  const big = st === 'Hold' || st === 'Stop';
  const s = big ? 104 : 76;
  const f = box(pg, { dir: 'H', w: s, h: s, r: s / 2, main: 'CENTER', cross: 'CENTER', fill: C.lime, glow: [C.lime, big ? 0.7 : 0.55, big ? 40 : 27] });
  if (st === 'Stop') box(f, { w: 30, h: 30, r: 8, fill: C.bg, n: 'stop' });
  else ic(f, st === 'Send' ? 'up' : 'mic', big ? 40 : 32, C.bg);
  return f;
};
makeSet(PG, 'Orb', [['State=Idle', orb('Idle')], ['State=Hold', orb('Hold')], ['State=Send', orb('Send')], ['State=Stop', orb('Stop')]], '唯一的说话入口。Idle 空闲；Hold 按住说；Send 免手持中再点即发送；Stop 跟读收音');

// 免手持的发送钮外圈是 5 分钟进度环，剩 30 秒转琥珀
makeSet(PG, 'SendRing', [['Left=Plenty', pg => sring(pg, 0.54, C.lime)], ['Left=Last30s', pg => sring(pg, 0.92, C.amber)]], '免手持发送钮：外圈走完即 5 分钟上限');
function sring(pg, v, c) {
  const f = box(pg, { w: 92, h: 92 });
  ring(f, 92, C.tx, 3, { a: 0.1, x: 0, y: 0 });
  const a = ring(f, 92, c, 3, { arc: v, x: 0, y: 0 }); a.name = 'progress'; a.strokeCap = 'ROUND';
  const o = COMP['Orb/State=Send'].createInstance(); f.appendChild(o); o.x = 8; o.y = 8;
  return f;
}

const iconBtn = (pg, k, o) => ib(pg, k, o);
function dockBase(pg) {
  const f = box(pg, { w: 328, h: 98 });
  box(f, { n: 'bar', w: 328, h: 68, r: 34, fill: C.s1, fa: 0.92, stroke: C.tx, sa: 0.06, bgblur: 20, x: 0, y: 30 });
  return f;
}
makeSet(PG, 'Dock', [
  ['State=Idle', pg => {
    const f = dockBase(pg);
    const l = ib(f, 'keyboard', { s: 44, is: 22, c: C.t2, x: 14, y: 42 }); l.name = 'keyboard';
    const r = ib(f, 'layer', { s: 44, is: 22, c: C.t2, x: 270, y: 42 }); r.name = 'chunks';
    const b = COMP['Badge'].createInstance(); f.appendChild(b); b.x = 298; b.y = 38;
    const o = COMP['Orb/State=Idle'].createInstance(); f.appendChild(o); o.x = 126; o.y = 0;
    return f;
  }],
  ['State=Free', pg => {
    const f = dockBase(pg);
    const x = ib(f, 'dismiss', { s: 44, is: 22, c: C.red, fill: C.red, fa: 0.14, x: 14, y: 42 }); x.name = 'cancel';
    const t = ib(f, 'edit', { s: 44, is: 20, c: C.lav, fill: C.lav, fa: 0.14, x: 66, y: 42 }); t.name = 'to-text';
    const ps = ib(f, 'pause', { s: 44, is: 20, c: C.tx, fill: C.s3, x: 270, y: 42 }); ps.name = 'pause';
    const o = COMP['SendRing/Left=Plenty'].createInstance(); f.appendChild(o); o.x = 118; o.y = -8;
    return f;
  }],
  ['State=Paused', pg => {
    const f = dockBase(pg);
    const d = ib(f, 'delete', { s: 44, is: 20, c: C.red, fill: C.red, fa: 0.14, x: 14, y: 42 }); d.name = 'delete';
    const t = ib(f, 'edit', { s: 44, is: 20, c: C.lav, fill: C.lav, fa: 0.14, x: 66, y: 42 }); t.name = 'to-text';
    const m = ib(f, 'mic', { s: 44, is: 20, c: C.lime, fill: C.lime, fa: 0.16, x: 270, y: 42 }); m.name = 'resume';
    const o = COMP['Orb/State=Send'].createInstance(); f.appendChild(o); o.x = 126; o.y = 0;
    return f;
  }]
], '语音坞。Idle：键盘 · 圆钮 · 语块牌堆；Free：免手持，作废 · 转文字 · 发送（带进度环）· 暂停；Paused：删除 · 转文字 · 发送 · 继续');

makeSet(PG, 'Timeline', [['Timeline', pg => {
  const f = box(pg, { dir: 'H', w: 300, h: 48, r: 24, pad: [0, 14, 0, 6], gap: 10, cross: 'CENTER', fill: C.s2, stroke: C.tx, sa: 0.08 });
  ib(f, 'play', { s: 36, is: 18, fill: C.lime, c: C.bg });
  const w = wave(f, WV(30), { h: 26, bw: 3, gap: 2, cut: 12 }); w.layoutGrow = 1;
  tx(f, '0:48 / 2:41', { s: 12, mono: 1, w: 'm', c: C.t2, n: 'time' });
  return f;
}]], '暂停后的试听时间轴');

makeSet(PG, 'RecMeter', [['RecMeter', pg => {
  const f = box(pg, { dir: 'V', w: 320, gap: 16, cross: 'CENTER' });
  const h = box(f, { dir: 'H', gap: 8, cross: 'CENTER' }); dot(h, 8, C.red, { glow: 0.8 }); tx(h, '收音中', { s: 13, w: 's', c: C.t2, n: 'state' });
  tx(f, '2:41', { s: 56, mono: 1, w: 'm', n: 'time' });
  wave(f, WV(38), { h: 64, bw: 4, gap: 4 });
  return f;
}]], '收音计时与实时电平，免手持与按住共用');

const bub = (role) => pg => {
  const me = role.startsWith('You');
  if (role === 'Typing') { const t = box(pg, { dir: 'H', gap: 6, pad: [16, 18], r: 22, rs: [22, 22, 22, 6], fill: C.s1, stroke: C.vio, sa: 0.6, glow: [C.vio, 0.35, 24] }); [1, 0.6, 0.3].forEach(a => dot(t, 9, C.lav, { a })); return t; }
  const live = role === 'Coach Live', pend = role === 'You Pending';
  const b = box(pg, { dir: 'V', pad: [12, 16], gap: 8, r: 22, rs: me ? [22, 22, 6, 22] : [22, 22, 22, 6], fill: me ? C.lime : C.s1, fa: pend ? 0.18 : 1, stroke: live ? C.vio : undefined, sa: 0.7, glow: live ? [C.vio, 0.4, 28] : undefined });
  if (pend) { box(b, { w: 200, h: 10, r: 5, fill: C.lime, fa: 0.6 }); box(b, { w: 130, h: 10, r: 5, fill: C.lime, fa: 0.35 }); return b; }
  tx(b, me ? 'I sleep not so good, my neighbor dog is barking all night.' : 'Morning! How did you sleep last night? Ready for a new week?', { s: 16, w: me ? 'm' : 'r', wd: me ? 236 : 252, lh: me ? 24 : 25, ls: me ? 0 : 1, c: me ? C.bg : C.tx, n: 'text' });
  return b;
};
makeSet(PG, 'Bubble', [['Role=Coach', bub('Coach')], ['Role=Coach Live', bub('Coach Live')], ['Role=Typing', bub('Typing')], ['Role=You', bub('You')], ['Role=You Pending', bub('You Pending')]], '青柠气泡是你，深灰是陪练；陪练出声时紫光描边，转写中你的气泡先以骨架占位');

const chip = (k) => pg => {
  const m = { Sound: [C.pink, 1, C.bg, 'sparkle', '发音 86'], Grammar: [C.lav, 0.16, C.lav, null, '语法 2 处'], Retry: [C.red, 0.16, C.red, 'retry', '重试评测'], Chunk: [C.lime, 0.12, C.lime, 'add', 'get a chance to'] }[k];
  const f = pill(pg, m[4], { h: 28, fill: m[0], fa: m[1], icon: m[3] || undefined, ic: m[2], c: m[2], is: 13, ts: 12 });
  return f;
};
makeSet(PG, 'ScoreChip', [['Kind=Sound', chip('Sound')], ['Kind=Grammar', chip('Grammar')], ['Kind=Retry', chip('Retry')], ['Kind=Chunk', chip('Chunk')]], '骑在你气泡下沿的回合成绩，点任一枚进复盘；Chunk 是陪练这句里可收的语块');

makeSet(PG, 'Recast', [['Recast', pg => {
  const b = box(pg, { dir: 'H', pad: [10, 12, 10, 14], gap: 10, r: 16, fill: C.lime, fa: 0.07, stroke: C.lime, sa: 0.3, cross: 'CENTER' });
  tx(b, 'I slept badly — my neighbor’s dog was barking all night.', { s: 14, w: 'r', wd: 214, lh: 20, c: C.t2, n: 'text', hl: [['slept badly', C.lime, 's'], ['neighbor’s', C.lime, 's']] });
  ib(b, 'mic', { s: 30, is: 15, fill: C.lime, fa: 0.16, c: C.lime }).name = 'shadow';
  return b;
}]], '就地重述：改动处青柠加粗，右侧小麦克风直接跟读');

const acts = on => pg => { const r = box(pg, { dir: 'H', gap: 6, cross: 'CENTER' }); ['speaker', 'translate', 'bookmark', 'copy'].forEach((k, i) => { const b = ib(r, k, { s: 32, is: 17, c: i === 0 && on ? C.lime : C.t3, fill: i === 0 && on ? C.lime : undefined, fa: 0.14 }); b.name = k; }); return r; };
makeSet(PG, 'ActionBar', [['State=Idle', acts(0)], ['State=Reading', acts(1)]], '陪练气泡下的朗读 · 译文 · 收藏 · 复制');

const stat = tone => pg => { const s = box(pg, { dir: 'H', h: 36, r: 18, pad: [0, 14], gap: 10, cross: 'CENTER', fill: C.s2, stroke: C.tx, sa: 0.08 }); dot(s, 8, tone === 'Coach' ? C.vio : C.lime, { glow: 0.9 }); tx(s, tone === 'Coach' ? '正在思考' : '正在转写', { s: 13, w: 'm', c: C.t2, n: 'label' }); box(s, { w: 1, h: 14, fill: C.tx, fa: 0.15 }); tx(s, tone === 'Coach' ? '停止' : '取消', { s: 13, w: 's', c: C.lime, n: 'action' }); return s; };
makeSet(PG, 'StatusPill', [['Tone=You', stat('You')], ['Tone=Coach', stat('Coach')]], '回合过场：转写、思考、播放');

makeSet(PG, 'Toast', [['Toast', pg => {
  const t = box(pg, { dir: 'H', w: 312, h: 52, r: 26, pad: [0, 8, 0, 16], gap: 10, cross: 'CENTER', fill: C.s3, shadow: 0.5 });
  ic(t, 'warning', 20, C.amber);
  const l = tx(t, '额度已用完', { s: 14, w: 'm', n: 'label' }); l.layoutGrow = 1;
  pill(t, '充值', { h: 36, fill: C.lime, c: C.bg, px: 16, tn: 'action' });
  return t;
}]], '错误只给一句和一个动作');

const tb = k => pg => {
  const f = box(pg, { dir: 'H', w: 360, h: 52, pad: [0, 14], gap: 8, cross: 'CENTER' });
  const L = { Chat: 'menu', Home: 'menu', Back: 'back', Close: 'dismiss' }[k];
  ib(f, L, { s: 40, is: 22 }).name = 'lead';
  const mid = box(f, { dir: 'V', grow: 1 }); mid.layoutSizingHorizontal = 'FILL';
  if (k !== 'Home') tx(mid, k === 'Chat' ? 'Morning chat' : '设置', { s: k === 'Chat' ? 18 : 20, w: 's', serif: 1, n: 'title' });
  if (k === 'Chat') tx(mid, '自由对练 · 第 4 回合', { s: 11, w: 'm', c: C.t3, n: 'sub' });
  if (k === 'Chat') ib(f, 'more', { s: 40, is: 22 }).name = 'trail';
  if (k === 'Home') ib(f, 'person', { s: 40, is: 22 }).name = 'trail';
  return f;
};
makeSet(PG, 'TopBar', [['Kind=Home', tb('Home')], ['Kind=Chat', tb('Chat')], ['Kind=Back', tb('Back')], ['Kind=Close', tb('Close')]], '顶栏贴状态栏下沿 y=40；Chat 左侧拉出会话记录');

makeSet(PG, 'StatusBar', [['StatusBar', pg => {
  const f = box(pg, { w: 360, h: 40 });
  tx(f, '9:41', { s: 14, w: 's', x: 26, y: 13 });
  const st = box(f, { dir: 'H', gap: 5, cross: 'CENTER', x: 286, y: 16 });
  box(st, { w: 16, h: 10, r: 2, fill: C.tx, fa: 0.9 }); box(st, { w: 22, h: 11, r: 3, stroke: C.tx, sa: 0.6 });
  return f;
}]]);
return { y: CY, sets: Object.keys(COMP).filter(k => !k.startsWith('Icon/')).length };
