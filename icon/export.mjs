// Makes every icon and picture of the project from icon.svg:   node icon/export.mjs
// Needs Node and Edge or Chrome, nothing else. To change the icon, replace icon.svg and run this again.
//
// icon.svg uses Android's 108 x 108 grid: only the middle 72 is visible, and only a circle of 66 always is.
// It may contain <path> elements only, with fill or stroke, so that it can become an Android drawable too.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import zlib from 'node:zlib';
import { spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const svg = fs.readFileSync(path.join(root, 'icon/icon.svg'), 'utf8');
const save = (file, data) => { fs.mkdirSync(path.dirname(path.join(root, file)), { recursive: true }); fs.writeFileSync(path.join(root, file), data); console.log(file); };

const paths = [...svg.matchAll(/<path\s([^>]*?)\/>/g)].map(m => Object.fromEntries([...m[1].matchAll(/([\w-]+)="([^"]*)"/g)].map(a => [a[1], a[2]])));
const back = paths.find(p => p.id === 'background');
const front = paths.filter(p => p !== back);
const xml = p => `<path ${Object.entries(p).filter(([k]) => k !== 'id').map(([k, v]) => `${k}="${v}"`).join(' ')}/>`;
const tile = `<rect width="108" height="108" fill="${back.fill}"/>${front.map(xml).join('')}`;

// ---- Pictures ----

/** The visible part of the icon, with corners as round as asked (0 to 36). */
const icon = (corner, size = 72) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="${size}" height="${size}"><clipPath id="c"><rect x="18" y="18" width="72" height="72" rx="${corner}"/></clipPath><g clip-path="url(#c)">${tile}</g></svg>`;
const banner = (w, h, mark, title, sub, line) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}">
  <rect width="${w}" height="${h}" fill="${back.fill}"/>
  <svg x="${h * 0.12}" y="${(h - mark) / 2}" width="${mark}" height="${mark}" viewBox="26 26 56 60">${front.map(xml).join('')}</svg>
  <g fill="#FFFFFF" font-family="Segoe UI, Roboto, Arial, sans-serif"><text x="${h * 0.12 + mark + h * 0.06}" y="${h / 2 - title * 0.18}" font-size="${title}" font-weight="600">PasteBounce</text>
  ${line.map((t, i) => `<text x="${h * 0.12 + mark + h * 0.06}" y="${h / 2 + sub * (1.2 + i * 1.45)}" font-size="${sub}">${t}</text>`).join('')}</g></svg>`;
const slogan = ['Share on your phone. Paste on your PC.', 'And back again.'];

const icoSizes = [16, 20, 24, 32, 40, 48, 64, 256];
const jobs = {
  ...Object.fromEntries(icoSizes.map(s => ['ico' + s, [icon(16), s, s]])),
  touch: [icon(0), 180, 180],
  play: [icon(0), 512, 512],
  readme: [icon(16), 256, 256],
  social: [banner(1280, 640, 330, 118, 42, slogan), 1280, 640],
  feature: [banner(1024, 500, 270, 92, 33, slogan), 1024, 500]
};

/** Draws everything in a browser window nobody sees, and reads the results back from the page. */
function render() {
  const browser = [process.env.BROWSER_PATH, 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    '/usr/bin/google-chrome', '/usr/bin/chromium', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].find(p => p && fs.existsSync(p));
  if (!browser) throw new Error('Edge or Chrome was not found. Set BROWSER_PATH to it.');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'icon-'));
  try {
    const page = path.join(work, 'page.html');
    fs.writeFileSync(page, `<!doctype html><meta charset="utf-8"><pre id="out"></pre><script>
      const jobs = ${JSON.stringify(jobs)}, out = {};
      Promise.all(Object.entries(jobs).map(([name, [svg, w, h]]) => new Promise(done => {
        const img = new Image(); img.onload = () => {
          const c = document.createElement('canvas'); c.width = w; c.height = h; const g = c.getContext('2d'); g.drawImage(img, 0, 0, w, h);
          out[name] = { png: c.toDataURL('image/png').split(',')[1], rgba: name.startsWith('ico') && w < 256 || name === 'feature' ? btoa(Array.from(g.getImageData(0, 0, w, h).data, v => String.fromCharCode(v)).join('')) : '' }; done(); };
        img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg); }))).then(() => { document.getElementById('out').textContent = JSON.stringify(out); });
    </script>`);
    const r = spawnSync(browser, ['--headless=new', '--disable-gpu', '--no-first-run', '--virtual-time-budget=8000', `--user-data-dir=${path.join(work, 'profile')}`, '--dump-dom', pathToFileURL(page).href], { encoding: 'utf8', maxBuffer: 1 << 28, timeout: 60000 });
    const json = r.stdout.match(/<pre id="out">(\{.*?\})<\/pre>/s);
    if (!json) throw new Error('The browser drew nothing. ' + r.stderr);
    return JSON.parse(json[1]);
  } finally { try { fs.rmSync(work, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 }); } catch { /* The browser may still be closing. */ } }
}

/** Google Play refuses a feature graphic with an alpha channel, and browsers always write one. */
function opaque(rgba, width, height) {
  const rows = Buffer.alloc(height * (1 + width * 3));
  for (let y = 0, to = 0; y < height; y++) {
    to++; // Filter type 0
    for (let x = 0; x < width; x++, to += 3) rgba.copy(rows, to, (y * width + x) * 4, (y * width + x) * 4 + 3);
  }
  const chunk = (type, data) => {
    const body = Buffer.concat([Buffer.from(type), data]), out = Buffer.alloc(body.length + 8);
    out.writeUInt32BE(data.length); body.copy(out, 4); out.writeUInt32BE(zlib.crc32(body), body.length + 4);
    return out;
  };
  const header = Buffer.from([0, 0, 0, 0, 0, 0, 0, 0, 8, 2, 0, 0, 0]);
  header.writeUInt32BE(width); header.writeUInt32BE(height, 4);
  return Buffer.concat([Buffer.from('\x89PNG\r\n\x1a\n', 'latin1'), chunk('IHDR', header), chunk('IDAT', zlib.deflateSync(rows, { level: 9 })), chunk('IEND', Buffer.alloc(0))]);
}

/** Small sizes as plain bitmaps, which every Windows program understands, and the big one as PNG. */
function ico(drawn) {
  const images = icoSizes.map(s => {
    if (s === 256) return Buffer.from(drawn.ico256.png, 'base64');
    const rgba = Buffer.from(drawn['ico' + s].rgba, 'base64'), maskRow = Math.ceil(s / 32) * 4, b = Buffer.alloc(40 + s * s * 4 + maskRow * s);
    b.writeUInt32LE(40, 0); b.writeInt32LE(s, 4); b.writeInt32LE(s * 2, 8); b.writeUInt16LE(1, 12); b.writeUInt16LE(32, 14);
    for (let y = 0; y < s; y++) for (let x = 0; x < s; x++) { const i = (y * s + x) * 4, o = 40 + ((s - 1 - y) * s + x) * 4; b[o] = rgba[i + 2]; b[o + 1] = rgba[i + 1]; b[o + 2] = rgba[i]; b[o + 3] = rgba[i + 3]; }
    return b;
  });
  const head = Buffer.alloc(6 + 16 * images.length);
  head.writeUInt16LE(1, 2); head.writeUInt16LE(images.length, 4);
  let offset = head.length;
  images.forEach((b, i) => { const o = 6 + 16 * i, s = icoSizes[i]; head[o] = head[o + 1] = s % 256; head.writeUInt16LE(1, o + 4); head.writeUInt16LE(32, o + 6); head.writeUInt32LE(b.length, o + 8); head.writeUInt32LE(offset, o + 12); offset += b.length; });
  return Buffer.concat([head, ...images]);
}

const drawn = render();
const png = name => Buffer.from(drawn[name].png, 'base64');
save('windows/app.ico', ico(drawn));
save('docs/favicon.ico', ico(drawn));
save('docs/icon.svg', icon(16));
save('docs/icon.png', png('readme'));
save('docs/apple-touch-icon.png', png('touch'));
save('docs/social.png', png('social'));
save('play/icon-512.png', png('play'));
save('play/feature-1024x500.png', opaque(Buffer.from(drawn.feature.rgba, 'base64'), 1024, 500));

// ---- Android ----

const names = { d: 'pathData', fill: 'fillColor', stroke: 'strokeColor', 'stroke-width': 'strokeWidth', 'stroke-linecap': 'strokeLineCap', 'stroke-linejoin': 'strokeLineJoin' };
const vectorPath = white => p => '<path ' + Object.entries(p).filter(([k, v]) => k in names && v !== 'none').map(([k, v]) => `android:${names[k]}="${white && v.startsWith('#') ? '#FFFFFF' : v}"`).join(' ') + ' />';
const head = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by icon/export.mjs. Change icon/icon.svg instead. -->\n';
const vector = (size, view, body) => `${head}<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="${size}dp" android:height="${size}dp" android:viewportWidth="${view}" android:viewportHeight="${view}">\n${body}\n</vector>\n`;
const indent = (n, list) => list.map(l => ' '.repeat(n) + l).join('\n');
const res = 'android/app/src/main/res/';
save(res + 'drawable/ic_launcher_background.xml', `${head}<shape xmlns:android="http://schemas.android.com/apk/res/android"><solid android:color="${back.fill}" /></shape>\n`);
save(res + 'drawable/ic_launcher_foreground.xml', vector(108, 108, indent(4, front.map(vectorPath(false)))));
save(res + 'drawable/ic_launcher_monochrome.xml', vector(108, 108, indent(4, front.map(vectorPath(true)))));
save(res + 'drawable/ic_notification.xml', vector(24, 60, `    <group android:translateX="-24" android:translateY="-25.5">\n${indent(8, front.map(vectorPath(true)))}\n    </group>`));
