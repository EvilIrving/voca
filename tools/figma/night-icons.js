// @icons 夜光 · 图标组件：Fluent System Icons 真实路径，24 栅格，矢量按比例缩放。已有的不重建，免得断开实例。
const PG = stage('21 · 夜光 · 组件');
await figma.setCurrentPageAsync(PG);
let sec = PG.children.find(n => n.name === 'Icon 图标');
if (!sec) { sec = box(PG, { n: 'Icon 图标', dir: 'H', w: 1200, pad: 40, gap: 20, wrap: 20, r: 32, fill: '#08080B' }); sec.x = 0; sec.y = 0; sec.layoutSizingVertical = 'HUG'; }
const made = [];
for (const name of Object.keys(ICONS)) {
  if (COMP['Icon/' + name]) continue;
  const svg = figma.createNodeFromSvg('<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24"><path d="' + ICONS[name] + '" fill="#F4F3F8"/></svg>');
  sec.appendChild(svg);
  for (const v of svg.findAll(x => x.type === 'VECTOR')) { v.constraints = { horizontal: 'SCALE', vertical: 'SCALE' }; v.fills = [p(C.tx)]; }
  const c = figma.createComponentFromNode(svg);
  c.name = 'Icon/' + name;
  c.description = 'Fluent System Icons · ' + name;
  made.push(c.id);
}
return { made: made.length, total: Object.keys(ICONS).length };
