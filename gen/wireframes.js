// Generates low-fidelity wireframes as standalone SVG files in docs/wireframes/.
// The Markdown doc links them as images; build.js inlines them into the web page.
// Run from the project root: node gen/wireframes.js
const fs = require('fs');

// ---------- palette and primitives ----------
const C = {
  ink: '#1f2933', mute: '#6b7580', line: '#c4cbd3', soft: '#f3f5f7', paper: '#ffffff',
  accent: '#ffd84a', blue: '#dbe8fb', amber: '#fdecc8', green: '#d7f0dd', red: '#f9d9d6', grey: '#e6e9ed'
};
// Status badge colours, shared with the UI conventions table in the doc
const STATUS = { DRAFT: C.grey, CONFIRMED: C.blue, RECEIVING: C.amber, PICKING: C.amber, ALLOCATED: C.blue,
  IN_PROGRESS: C.amber, DONE: C.green, SHIPPED: C.green, COMPLETED: C.green, CANCELLED: C.red, PENDING: C.grey };

const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const rect = (x, y, w, h, o = {}) =>
  `<rect x="${x}" y="${y}" width="${w}" height="${h}" rx="${o.r ?? 4}" fill="${o.fill ?? 'none'}" stroke="${o.stroke ?? C.line}"${o.dash ? ' stroke-dasharray="4 3"' : ''}/>`;
const text = (x, y, s, o = {}) =>
  `<text x="${x}" y="${y}" font-size="${o.size ?? 12}" font-weight="${o.weight ?? 400}" fill="${o.fill ?? C.ink}" text-anchor="${o.anchor ?? 'start'}">${esc(s)}</text>`;
const line = (x1, y1, x2, y2, o = {}) => `<line x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}" stroke="${o.stroke ?? C.line}"/>`;
const btn = (x, y, w, label, primary = false, h = 30) =>
  rect(x, y, w, h, { fill: primary ? C.ink : C.paper, stroke: primary ? C.ink : C.line }) +
  text(x + w / 2, y + h / 2 + 4, label, { anchor: 'middle', fill: primary ? '#fff' : C.ink, weight: 600 });
const input = (x, y, w, placeholder, h = 30) =>
  rect(x, y, w, h, { fill: C.paper }) + text(x + 10, y + h / 2 + 4, placeholder, { fill: C.mute });
const badge = (x, y, status, label = status) => {
  const w = label.length * 7 + 16;
  return rect(x, y, w, 20, { fill: STATUS[status] || C.grey, stroke: 'none', r: 10 }) +
    text(x + w / 2, y + 14, label, { size: 11, weight: 600, anchor: 'middle' });
};
// cols: [[header, width, align?]]; rows: arrays of cells; a cell may be {badge:'STATUS'} or {bar:0..1}
function table(x, y, cols, rows, o = {}) {
  const rh = o.rh ?? 34;
  const w = cols.reduce((a, c) => a + c[1], 0);
  let out = rect(x, y, w, 32, { fill: C.soft, stroke: 'none', r: 0 });
  let cx = x;
  for (const [h, cw, al] of cols) {
    out += text(al === 'right' ? cx + cw - 10 : cx + 10, y + 21, h, { weight: 700, fill: C.mute, anchor: al === 'right' ? 'end' : 'start' });
    cx += cw;
  }
  rows.forEach((r, i) => {
    const ry = y + 32 + i * rh;
    out += line(x, ry + rh, x + w, ry + rh);
    if (o.highlight === i) out += rect(x, ry, w, rh, { fill: '#fff8d6', stroke: 'none', r: 0 });
    cx = x;
    r.forEach((cell, j) => {
      const [, cw, al] = cols[j];
      if (cell && cell.badge) out += badge(cx + 8, ry + 7, cell.badge, cell.label);
      else if (cell && cell.bar !== undefined) {
        out += rect(cx + 10, ry + 13, cw - 20, 8, { fill: C.grey, stroke: 'none' }) +
          rect(cx + 10, ry + 13, (cw - 20) * cell.bar, 8, { fill: C.ink, stroke: 'none' });
      } else if (cell === '[ ]') out += rect(cx + 10, ry + 10, 14, 14, { fill: C.paper, r: 3 });
      else if (cell === '[x]') out += rect(cx + 10, ry + 10, 14, 14, { fill: C.ink, stroke: C.ink, r: 3 });
      else out += text(al === 'right' ? cx + cw - 10 : cx + 10, ry + rh / 2 + 4, cell ?? '', { anchor: al === 'right' ? 'end' : 'start' });
      cx += cw;
    });
  });
  return out;
}
const note = (x, y, n) =>
  `<circle cx="${x}" cy="${y}" r="9" fill="${C.accent}" stroke="${C.ink}"/>` + text(x, y + 4, n, { size: 11, weight: 700, anchor: 'middle' });
const svg = (w, h, body, label) =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" role="img" aria-label="${esc(label)}" font-family="Manrope, system-ui, Segoe UI, sans-serif">` +
  `<rect width="${w}" height="${h}" fill="${C.paper}"/>${body}</svg>\n`;

// ---------- desktop shell ----------
const MENU = [
  ['Overview', ['Dashboard']],
  ['Inbound', ['Inbound orders', 'Receiving', 'Returns']],
  ['Outbound', ['Outbound orders', 'Pick waves', 'Packing', 'Shipments']],
  ['Inventory', ['Stock lookup', 'Stock ledger', 'Stock counts', 'Adjustments']],
  ['Tasks', ['Task board']],
  ['Master data', ['Products', 'Locations', 'Partners']],
  ['System', ['Users', 'Settings']]
];
function shell(W, H, active, crumbs, title, body) {
  let s = rect(0, 0, W, 52, { fill: C.ink, stroke: 'none', r: 0 }) +
    text(20, 32, 'WMS', { size: 18, weight: 700, fill: '#fff' }) +
    rect(90, 12, 170, 28, { fill: '#2c3640', stroke: '#3c4752' }) + text(102, 31, 'Kho Hà Nội (HN01)  ▾', { fill: '#fff' }) +
    rect(W - 610, 12, 300, 28, { fill: '#2c3640', stroke: '#3c4752' }) + text(W - 598, 31, 'Search SKU, document no., bin…  (Ctrl+K)', { fill: '#aab4be' }) +
    text(W - 290, 31, 'EN ▾    Alerts (3)    Nguyễn Văn A  ▾', { fill: '#fff' });
  s += rect(0, 52, 210, H - 52, { fill: C.soft, stroke: 'none', r: 0 });
  let y = 80;
  for (const [g, items] of MENU) {
    s += text(20, y, g, { size: 11, weight: 700, fill: C.mute });
    y += 20;
    for (const it of items) {
      if (it === active) s += rect(10, y - 15, 190, 24, { fill: C.paper, stroke: C.line });
      s += text(28, y + 1, it, { weight: it === active ? 700 : 400 });
      y += 26;
    }
    y += 6;
  }
  s += text(234, 80, crumbs, { fill: C.mute }) + text(234, 112, title, { size: 22, weight: 700 });
  return svg(W, H, s + body, title);
}

const files = {};

// 1. Dashboard
files['dashboard.svg'] = shell(1200, 760, 'Dashboard', 'Overview', 'Dashboard', (() => {
  let b = '';
  const kpi = [['Open orders', '48', '12 due today'], ['Inbound today', '9', '3 being received'],
    ['Open tasks', '126', '31 picking · 18 putaway'], ['Warehouse fill', '72%', '1,240 / 1,720 bins']];
  kpi.forEach(([t, v, d], i) => {
    const x = 234 + i * 238;
    b += rect(x, 134, 224, 104, { fill: C.paper }) + text(x + 16, 160, t, { fill: C.mute }) +
      text(x + 16, 200, v, { size: 30, weight: 700 }) + text(x + 16, 224, d, { size: 11, fill: C.mute });
  });
  b += rect(234, 254, 600, 280, { fill: C.paper }) + text(250, 280, 'Inbound vs outbound, last 14 days', { weight: 700 });
  for (let i = 0; i < 14; i++) {
    const x = 262 + i * 40, h1 = 40 + ((i * 37) % 90), h2 = 30 + ((i * 53) % 110);
    b += rect(x, 510 - h1, 14, h1, { fill: C.line, stroke: 'none', r: 2 }) + rect(x + 16, 510 - h2, 14, h2, { fill: C.ink, stroke: 'none', r: 2 });
  }
  b += line(250, 510, 818, 510) + text(250, 526, '■ inbound   ■ outbound', { size: 11, fill: C.mute });
  b += rect(850, 254, 330, 280, { fill: C.paper }) + text(866, 280, 'Alerts', { weight: 700 });
  [['Below minimum stock', '14 SKU', 'RECEIVING'], ['Expiring (60 days)', '6 lots', 'CANCELLED'], ['Adjustments to approve', '3 docs', 'CONFIRMED'],
    ['Orders short', '2 orders', 'CANCELLED'], ['Last night reconciliation gaps', '0', 'DONE']].forEach(([t, v, st], i) => {
    const y = 300 + i * 44;
    b += line(866, y + 34, 1164, y + 34) + text(866, y + 22, t) + badge(1080, y + 8, st, v);
  });
  b += rect(234, 550, 946, 190, { fill: C.paper }) + text(250, 576, 'Outbound orders due today', { weight: 700 });
  b += table(250, 590, [['Order no.', 150], ['Customer', 260], ['Carrier', 150], ['Progress', 220], ['Status', 134]], [
    ['PX-20261210-0021', 'Công ty TNHH Minh An', 'GHN', { bar: 0.7 }, { badge: 'PICKING' }],
    ['PX-20261210-0024', 'Siêu thị Hoa Mai', 'Viettel Post', { bar: 0.3 }, { badge: 'ALLOCATED' }],
    ['PX-20261210-0027', 'Cửa hàng Bình Minh', 'GHTK', { bar: 1 }, { badge: 'SHIPPED' }]]);
  return b + note(221, 146, 1) + note(842, 266, 2);
})());

// 2. Outbound order list (list page pattern)
files['outbound-list.svg'] = shell(1200, 760, 'Outbound orders', 'Outbound / Orders', 'Outbound orders', (() => {
  let b = btn(1050, 92, 130, '+ New order', true);
  const tabs = [['All', 312], ['Draft', 6], ['Confirmed', 14], ['Allocated', 21], ['Picking', 9], ['Packed', 4], ['Shipped', 258]];
  let x = 234;
  tabs.forEach(([t, n], i) => {
    const w = t.length * 7 + 46;
    b += text(x, 152, `${t} (${n})`, { weight: i === 3 ? 700 : 400, fill: i === 3 ? C.ink : C.mute });
    if (i === 3) b += line(x, 162, x + w - 12, 162, { stroke: C.ink });
    x += w;
  });
  b += line(234, 163, 1180, 163);
  b += input(234, 178, 260, 'Search order no., external ref, customer') + input(504, 178, 160, 'Customer ▾') + input(674, 178, 150, 'Carrier ▾') +
    input(834, 178, 180, 'Due: today ▾') + btn(1024, 178, 70, 'Filter') + btn(1104, 178, 76, 'Excel');
  b += rect(234, 222, 946, 40, { fill: '#fff8d6', stroke: C.accent }) + text(250, 247, '3 orders selected', { weight: 700 }) +
    btn(870, 227, 110, 'Re-allocate') + btn(990, 227, 180, 'Create pick wave (3)', true);
  b += table(234, 276, [['', 40], ['Order no.', 160], ['External ref', 120], ['Customer', 210], ['Priority', 70, 'right'], ['Due date', 110], ['Lines', 80, 'right'], ['Allocation', 156]], [
    ['[x]', 'PX-20261210-0024', 'SHP-88123', 'Siêu thị Hoa Mai', '1', '10/12/2026', '4', { badge: 'ALLOCATED', label: 'Full' }],
    ['[x]', 'PX-20261210-0025', 'SHP-88131', 'Nhà thuốc An Khang', '3', '10/12/2026', '2', { badge: 'ALLOCATED', label: 'Full' }],
    ['[ ]', 'PX-20261210-0026', 'LZ-551902', 'Cửa hàng Phúc Lộc', '5', '11/12/2026', '6', { badge: 'CANCELLED', label: 'Short 40' }],
    ['[x]', 'PX-20261210-0028', 'SHP-88140', 'Công ty TNHH Minh An', '5', '11/12/2026', '3', { badge: 'ALLOCATED', label: 'Full' }],
    ['[ ]', 'PX-20261210-0029', '—', 'Transfer to HCM01', '5', '12/12/2026', '12', { badge: 'ALLOCATED', label: 'Full' }]], { highlight: 2 });
  b += text(234, 600, 'Showing 1–20 of 21', { fill: C.mute }) + btn(1040, 584, 60, '‹ Prev') + btn(1110, 584, 70, 'Next ›');
  return b + note(221, 150, 1) + note(221, 190, 2) + note(221, 242, 3) + note(221, 400, 4);
})());

// 3. Inbound order detail (document page pattern)
files['inbound-detail.svg'] = shell(1200, 760, 'Inbound orders', 'Inbound / Inbound orders / PN-20261210-0003', 'PN-20261210-0003', (() => {
  let b = badge(440, 96, 'RECEIVING', 'Receiving');
  b += btn(800, 92, 90, 'Print labels') + btn(900, 92, 80, 'Close order') + btn(990, 92, 190, 'Receive (open PDA)', true);
  const info = [['Supplier', 'Công ty CP Sữa ABC'], ['Type', 'Purchase (PURCHASE)'], ['ERP PO no.', 'PO-2026-0456'],
    ['Expected date', '12/12/2026'], ['Created by', 'Trần Thị B · 10/12 08:12'], ['Note', 'Giao buổi sáng']];
  b += rect(234, 134, 946, 92, { fill: C.paper });
  info.forEach(([k, v], i) => {
    const x = 250 + (i % 3) * 310, y = 160 + Math.floor(i / 3) * 40;
    b += text(x, y, k, { size: 11, fill: C.mute }) + text(x, y + 18, v, { weight: 600 });
  });
  const tabs = ['Lines (3)', 'Receipts (2)', 'Putaway tasks (5)', 'History'];
  let x = 234;
  tabs.forEach((t, i) => {
    b += text(x, 256, t, { weight: i === 0 ? 700 : 400, fill: i === 0 ? C.ink : C.mute });
    if (i === 0) b += line(x, 266, x + t.length * 7, 266, { stroke: C.ink });
    x += t.length * 7 + 34;
  });
  b += line(234, 267, 1180, 267);
  b += table(234, 282, [['#', 40], ['Product', 260], ['UoM', 80], ['Lot / expiry', 170], ['Expected', 90, 'right'], ['Received', 90, 'right'], ['Progress', 140], ['QC', 76]], [
    ['1', 'SP-012 · Sữa hộp 180ml', 'Ctn 48', 'L2611 · 30/11/2027', '50', '10', { bar: 0.2 }, { badge: 'RECEIVING', label: 'Pending' }],
    ['2', 'SP-015 · Nước suối 500ml', 'Pcs', '—', '200', '200', { bar: 1 }, { badge: 'DONE', label: 'Passed' }],
    ['3', 'SP-031 · Bánh quy bơ 300g', 'Box', 'L2610 · 15/06/2027', '120', '0', { bar: 0 }, { badge: 'PENDING', label: '—' }]]);
  b += rect(234, 430, 946, 250, { fill: C.soft, stroke: 'none' }) + text(250, 456, 'Line 1 · scans', { weight: 700 });
  b += table(250, 470, [['Time', 150], ['Received by', 160], ['Bin', 110], ['Lot', 100], ['Qty (base)', 110, 'right'], ['Damaged', 80, 'right'], ['QC', 204]], [
    ['10/12 09:41', 'Nguyễn Văn A', 'RCV-01', 'L2611', '480', '0', { badge: 'RECEIVING', label: 'QC pending' }],
    ['10/12 09:44', 'Nguyễn Văn A', 'RCV-01', 'L2611', '0', '48', { badge: 'CANCELLED', label: 'Damaged' }]]);
  b += btn(1010, 620, 154, 'Record QC result', true);
  return b + note(221, 104, 1) + note(221, 146, 2) + note(221, 260, 3) + note(221, 330, 4) + note(242, 450, 5);
})());

// 4. Inventory lookup
files['inventory.svg'] = shell(1200, 760, 'Stock lookup', 'Inventory / Stock lookup', 'Stock lookup', (() => {
  let b = btn(1096, 92, 84, 'Excel');
  b += input(234, 136, 280, 'SKU, name, barcode') + input(524, 136, 140, 'Category ▾') + input(674, 136, 140, 'Zone ▾') +
    input(824, 136, 170, 'Status: Available ▾') + input(1004, 136, 176, 'Expires before…');
  b += text(234, 194, 'Xem theo:', { fill: C.mute }) + btn(300, 178, 90, 'Product', true) + btn(396, 178, 80, 'Bin') + btn(482, 178, 60, 'Lot');
  b += table(234, 222, [['', 30], ['Product', 290], ['On hand', 110, 'right'], ['Reserved', 110, 'right'], ['Available', 110, 'right'], ['Minimum', 100, 'right'], ['Bins', 86, 'right'], ['Nearest expiry', 110]], [
    ['▾', 'SP-012 · Sữa hộp 180ml', '6.240', '1.200', '5.040', '2.000', '4', { badge: 'RECEIVING', label: '30/09/2027' }],
    ['', '   A-01-02-03 · L2609 · Exp 30/09/2027', '2.400', '1.200', '1.200', '', '', ''],
    ['', '   A-01-03-01 · L2611 · Exp 30/11/2027', '3.360', '0', '3.360', '', '', ''],
    ['', '   RCV-01 · L2611 · QC pending', '480', '0', '—', '', '', ''],
    ['▸', 'SP-015 · Nước suối 500ml', '1.850', '300', '1.550', '2.000', '3', ''],
    ['▸', 'SP-031 · Bánh quy bơ 300g', '96', '0', '96', '50', '1', { badge: 'CANCELLED', label: '05/01/2027' }]], { highlight: 4 });
  b += text(234, 480, 'Yellow row: available below minimum stock. Click a child row to open the ledger for that bin and lot.', { fill: C.mute });
  b += rect(234, 490, 946, 150, { fill: C.soft, stroke: 'none' }) + text(250, 516, 'Quick actions on the stock row', { weight: 700 });
  b += btn(250, 532, 150, 'Move stock') + btn(410, 532, 150, 'Change status') + btn(570, 532, 160, 'New adjustment') + btn(740, 532, 170, 'Spot count');
  b += text(250, 590, 'Buttons appear only with the matching permission (INVENTORY_MOVE, INVENTORY_ADJUST, COUNT_MANAGE).', { fill: C.mute });
  return b + note(221, 150, 1) + note(221, 192, 2) + note(221, 290, 3) + note(221, 548, 4);
})());

// 5. PDA screens (three phones side by side)
function phone(x, title, back, body) {
  const W = 340, H = 640;
  return rect(x, 20, W, H, { fill: C.paper, stroke: C.ink, r: 24 }) + rect(x, 20, W, 56, { fill: C.ink, stroke: C.ink, r: 24 }) +
    rect(x, 52, W, 24, { fill: C.ink, stroke: 'none', r: 0 }) +
    text(x + 18, 56, back ? '‹' : '☰', { size: 20, fill: '#fff', weight: 700 }) + text(x + 44, 55, title, { size: 16, weight: 700, fill: '#fff' }) +
    text(x + W - 18, 55, 'HN01 · EN', { size: 12, fill: '#aab4be', anchor: 'end' }) + body;
}
files['pda.svg'] = svg(1120, 690, (() => {
  let s = '';
  // Home
  let h = text(40, 106, 'Hi, Lê Văn C · Morning shift', { fill: C.mute });
  [['Receiving', '2'], ['Putaway', '18'], ['Picking', '31'], ['Packing', '4'], ['Stock counts', '6'], ['Move stock', ''], ['Replenish', '3'], ['Lookup', '']].forEach(([t, n], i) => {
    const x = 36 + (i % 2) * 150, y = 122 + Math.floor(i / 2) * 104;
    h += rect(x, y, 138, 92, { fill: i === 2 ? C.accent : C.soft, stroke: i === 2 ? C.ink : C.line, r: 12 }) +
      text(x + 14, y + 54, t, { size: 15, weight: 700 }) + (n ? text(x + 124, y + 26, n, { size: 13, weight: 700, anchor: 'end', fill: C.mute }) : '');
  });
  h += btn(36, 562, 288, 'Get next task', true, 52);
  s += phone(20, 'Home', false, h);
  // Pick task
  let p = text(400, 104, 'Task 4 / 12 · Wave DS-20261210-0007', { fill: C.mute }) + rect(400, 112, 300, 6, { fill: C.grey, stroke: 'none', r: 3 }) +
    rect(400, 112, 100, 6, { fill: C.ink, stroke: 'none', r: 3 });
  p += text(400, 146, '1  Go to bin', { weight: 700, fill: C.mute }) + text(550, 196, 'A-01-02-03', { size: 34, weight: 700, anchor: 'middle' }) +
    rect(626, 128, 74, 22, { fill: STATUS.DONE, stroke: 'none', r: 11 }) + text(663, 143, '✓ scanned', { size: 11, weight: 700, anchor: 'middle' });
  p += line(400, 216, 700, 216) + text(400, 242, '2  Pick product', { weight: 700, fill: C.mute }) +
    text(400, 270, 'SP-012 · Sữa hộp 180ml', { size: 16, weight: 700 }) + text(400, 292, 'Lot L2609 · Exp 30/09/2027') +
    rect(400, 304, 300, 64, { fill: C.soft, stroke: 'none', r: 10 }) + text(416, 330, 'To pick', { fill: C.mute }) +
    text(416, 356, '50 pcs', { size: 20, weight: 700 }) + text(684, 356, '= 1 ctn + 2 pcs', { anchor: 'end', fill: C.mute });
  p += rect(400, 382, 300, 52, { fill: C.paper, stroke: C.ink, r: 10, dash: true }) + text(550, 413, '▮▮▮  Scan product barcode', { anchor: 'middle', weight: 600 });
  p += text(400, 462, '3  Quantity picked', { weight: 700, fill: C.mute }) + btn(400, 472, 52, '−', false, 52) +
    rect(460, 472, 180, 52, { fill: C.paper, r: 10 }) + text(550, 506, '50', { size: 22, weight: 700, anchor: 'middle' }) + btn(648, 472, 52, '+', false, 52);
  p += btn(400, 546, 140, 'Short pick', false, 48) + btn(548, 546, 152, 'Confirm', true, 48) +
    text(550, 624, 'Target: PACK-01 · Wrong scans vibrate and show an error', { size: 11, anchor: 'middle', fill: C.mute });
  s += phone(380, 'Picking', true, p);
  // Receive scan
  let r = text(760, 104, 'PN-20261210-0003 · Công ty CP Sữa ABC', { fill: C.mute }) +
    rect(760, 116, 300, 52, { fill: C.paper, stroke: C.ink, r: 10, dash: true }) + text(910, 147, '▮▮▮  Scan barcode', { anchor: 'middle', weight: 600 });
  r += rect(760, 180, 300, 196, { fill: STATUS.DONE, stroke: 'none', r: 12 }) + text(776, 206, 'Just scanned', { size: 11, weight: 700, fill: C.mute }) +
    text(776, 230, 'SP-012 · Sữa hộp 180ml', { size: 15, weight: 700 }) + text(776, 250, 'Carton barcode · 1 ctn = 48 pcs');
  r += input(776, 262, 130, 'Qty: 10 ctn') + input(914, 262, 130, 'Damaged: 0') + input(776, 300, 130, 'Lot: L2611') + input(914, 300, 130, 'HSD: 30/11/2027');
  r += btn(776, 338, 268, 'Record', true, 30);
  r += text(760, 404, 'Still to receive', { weight: 700 });
  [['SP-012 Sữa hộp 180ml', '40 / 50 ctn'], ['SP-031 Bánh quy bơ 300g', '120 / 120 box'], ['SP-015 Nước suối 500ml', 'done ✓']].forEach(([t, v], i) => {
    const y = 418 + i * 46;
    r += rect(760, y, 300, 40, { fill: C.soft, stroke: 'none', r: 8 }) + text(774, y + 25, t) + text(1046, y + 25, v, { anchor: 'end', weight: 700 });
  });
  r += btn(760, 572, 300, 'Complete receipt', false, 48);
  s += phone(740, 'Receiving', true, r);
  return s;
})(), 'PDA screens: home, picking, receiving');

fs.mkdirSync('docs/wireframes', { recursive: true });
for (const [name, content] of Object.entries(files)) fs.writeFileSync('docs/wireframes/' + name, content);
console.log(Object.keys(files).join(', '));
