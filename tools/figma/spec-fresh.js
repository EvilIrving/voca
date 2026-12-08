// 焕新规范卡：果汁橙的色板、字体、形状与动效，单独一张，不依赖 tokens.js 的旧文案。
let page = figma.root.children.find(pn => pn.name === '14 · 规范 · 焕新');
if (!page) { page = figma.createPage(); page.name = '14 · 规范 · 焕新'; }
await figma.setCurrentPageAsync(page);
page.children.filter(n => n.name.indexOf('FRESH') === 0).forEach(n => n.remove());

const W = 1240;
const root = frame(page, 'FRESH 00 · 设计规范', { w: W, dir: 'VERTICAL', gap: 40, pl: 56, pr: 56, pt: 56, pb: 64, fill: C.paper, radius: 28, x: 0, y: 0 });
t(root, 'Voca', { font: BRAND, size: 56, lh: 60 });
t(root, '果汁橙 · 设计规范', { font: F.cnMd, size: 18, color: C.ink3 });

function section(title) {
  const s = frame(root, 'sec ' + title, { dir: 'VERTICAL', gap: 18 });
  s.layoutSizingHorizontal = 'FILL';
  t(s, title, { font: ff('Bricolage Grotesque', 'Bold'), size: 26, lh: 32 });
  return s;
}
function row(parent, gap) { const r = frame(parent, 'row', { dir: 'HORIZONTAL', gap: gap || 16 }); r.layoutWrap = 'WRAP'; r.counterAxisSpacing = 20; r.layoutSizingHorizontal = 'FILL'; return r; }
function card(parent, w, fill) { const c = frame(parent, 'card', { w: w, dir: 'VERTICAL', gap: 10, pl: 16, pr: 16, pt: 16, pb: 16, fill: fill || C.card, stroke: C.hair, radius: 16 }); return c; }

const pal = section('色板');
const groups = [
  ['底与纸', [['奶油底', '#FFF6E8'], ['纸白', '#FFFFFF'], ['浅杏', '#FFEFD9'], ['细线', '#EADBC4']]],
  ['墨', [['墨', '#1A1714'], ['墨二', '#3A332C'], ['墨三', '#7A6F62'], ['墨四', '#A79A89']]],
  ['强调', [['橘子', '#FF5B1F'], ['深橘', '#E5450A'], ['橘浅', '#FFE1CF'], ['阳光黄', '#FFD23F'], ['薄荷绿', '#12A150'], ['绿浅', '#DDF5E3'], ['警示红', '#E5484D']]],
  ['打卡热力', [['空', '#FFEFD9'], ['1–4 分', '#FFE08A'], ['5–14 分', '#FFD23F'], ['15–29 分', '#FF9A3D'], ['30 分以上', '#FF5B1F']]]
];
for (const [g, items] of groups) {
  t(pal, g, { font: F.cnMd, size: 14, color: C.ink3 });
  const r = row(pal, 18);
  for (const [label, hex] of items) {
    const sw = frame(r, 'swatch ' + label, { w: 128, dir: 'VERTICAL', gap: 8 });
    const chip = frame(sw, 'chip', { w: 128, h: 84, fill: hex, stroke: C.hair, radius: 16 });
    t(sw, label, { font: F.cnMd, size: 13 });
    t(sw, hex, { font: F.mono, size: 11, color: C.ink3 });
  }
}
t(pal, '橘子是「你在说话」的颜色，只给你的气泡、主按钮、录音键与当前朗读词；阳光黄只给分数与高亮；薄荷绿只给改写后的地道表达。大面积永远是奶油底加纸白卡，彩色只占小块，热闹但不吵。', { font: F.cn, size: 14, color: C.ink2, width: 1000, lh: 24 });

const ty = section('字体');
const types = [
  ['品牌字样', 'Voca', BRAND, 40],
  ['页面标题 · Figtree Bold 20', 'Morning chat', ff('Figtree', 'Bold'), 20],
  ['气泡英文 · Figtree Medium 16 / 23', 'Did you get a chance to talk to your neighbor?', ff('Figtree', 'Medium'), 16],
  ['例句 · Figtree Medium Italic 14', 'Are you craving an Americano or something else?', ff('Figtree', 'Medium Italic'), 14],
  ['中文 · Noto Sans SC 14 / Medium', '没睡好，想来一杯热美式', F.cn, 14],
  ['音标与数据 · JetBrains Mono 11', '/slept ˈbædli/  0:16,4', F.mono, 11]
];
for (const [label, sample, font, size] of types) {
  const r = frame(ty, 'type ' + label, { dir: 'HORIZONTAL', gap: 24, cross: 'CENTER' });
  t(r, label, { font: F.cn, size: 13, color: C.ink3, width: 280 });
  t(r, sample, { font: font, size: size, lh: Math.round(size * 1.4) });
}

const sh = section('形状与质感');
const sr = row(sh, 24);
const shapes = [['小胶囊 10', 10], ['控件 15', 15], ['卡片 18', 18], ['气泡 22 · 尾角 6', 22], ['抽屉 32', 32]];
for (const [label, r] of shapes) {
  const c = frame(sr, 'shape ' + label, { w: 150, dir: 'VERTICAL', gap: 10 });
  const b = frame(c, 'box', { w: 150, h: 96, fill: C.card, stroke: C.hair, radius: r / 1.22 });
  if (label.indexOf('气泡') === 0) { b.bottomLeftRadius = 6; }
  t(c, label, { font: F.cnMd, size: 13 });
}
const press = frame(sr, 'press', { dir: 'VERTICAL', gap: 10 });
const pr = frame(press, 'pair', { dir: 'HORIZONTAL', gap: 16, h: 96, cross: 'CENTER' });
const b1 = frame(pr, 'btn idle', { h: 48, dir: 'HORIZONTAL', main: 'CENTER', cross: 'CENTER', pl: 22, pr: 22, fill: C.clay, radius: 999 });
t(b1, '收进生词本', { font: F.cnMd, size: 15, color: '#FFFFFF' });
const b2 = frame(pr, 'btn pressed', { h: 48, dir: 'HORIZONTAL', main: 'CENTER', cross: 'CENTER', pl: 22, pr: 22, fill: C.clayDeep, radius: 999 });
b2.strokes = [p(C.ink)]; b2.strokeWeight = 1.5; b2.effects = [];
t(b2, '收进生词本', { font: F.cnMd, size: 15, color: '#FFFFFF' });
t(press, '常态与按下', { font: F.cnMd, size: 13 });
t(sh, '所有浮在纸面上的东西都带 1.5 dp 墨色描边，卡片、气泡与主按钮另加一层向下 3 dp、不模糊的墨色硬投影，像贴在纸上的贴纸。按下时整块下沉 3 dp 并收掉投影，松手弹回，这是全局唯一的按压反馈。分隔线与输入框内部细线用 #EADBC4，不上墨色。', { font: F.cn, size: 14, color: C.ink2, width: 1000, lh: 24 });

const mo = section('动效');
const mr = row(mo, 16);
const motions = [
  ['气泡入场', '从尾角那一侧由 0.86 倍弹到 1 倍，同时上移 8 dp 淡入；弹簧刚度 420、阻尼比 0.62，带一次轻微回弹。'],
  ['按压下沉', '按下 70 ms 内位移 3 dp 并收掉硬投影，松手用刚度 600、阻尼比 0.5 的弹簧弹回。'],
  ['分数揭晓', '评测回来后分数胶囊从 0 滚到实际值，600 ms，落定时放大到 1.08 倍再回到 1，85 分以上加一圈阳光黄光点散开。'],
  ['朗读高亮', '当前词换成橘子色并加下划线，游标前后 10 字过渡；读过的字回到墨色，未读保持墨四。'],
  ['录音呼吸', '圆钮外两层橘色光晕随电平在 1.0 到 1.6 倍间呼吸，锁定与取消时圆钮做一次 0.92 倍的回弹。'],
  ['收进生词本', '书本角标跳动一次（上移 6 dp 再落回），数字加一时纵向翻动。']
];
for (const [title, body] of motions) {
  const c = card(mr, 360);
  t(c, title, { font: ff('Figtree', 'Bold'), size: 16 });
  t(c, body, { font: F.cn, size: 13, color: C.ink2, width: 328, lh: 21 });
}
return { id: root.id, h: root.height };
