// node test/run.js SMALLSITE APKDIR [--big SITE BIGNEW] [--shots DIR SITE]
const { chromium } = require('playwright');
const http = require('http'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const [small, apks, ...rest] = process.argv.slice(2);
const A = n => path.join(apks, n);
let root, mode = {}, sent = 0, hits = 0;

const server = http.createServer((q, r) => {
  const rel = decodeURIComponent(q.url.split('?')[0]).replace(/\/$/, '/index.html'), f = path.join(root, rel);
  if (!fs.existsSync(f)) return r.writeHead(404).end();
  const data = rel.startsWith('/data/');
  if (data) hits++;
  if (data && mode.gone) return r.writeHead(404).end();
  if (data && mode.down) return q.socket.destroy();
  const size = fs.statSync(f).size;
  let [a, b] = [0, size - 1], code = 200;
  const m = /bytes=(\d+)-(\d+)/.exec(q.headers.range || '');
  if (m && !mode.noRange) { a = +m[1]; b = Math.min(+m[2], b); code = 206; }
  const fd = fs.openSync(f), body = Buffer.alloc(b - a + 1);
  fs.readSync(fd, body, 0, body.length, a); fs.closeSync(fd);
  if (data && mode.corrupt > 0) { mode.corrupt--; body[body.length >> 1] ^= 1; }
  const type = { '.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json' }[path.extname(f)] || 'application/octet-stream';
  r.writeHead(code, { 'Content-Type': type, 'Content-Length': body.length, ...(code === 206 && { 'Content-Range': `bytes ${a}-${b}/${size}` }) });
  if (data && mode.drop > 0) { mode.drop--; r.write(body.subarray(0, body.length >> 1), () => setTimeout(() => q.socket.destroy(), 20)); return; }
  if (data) sent += body.length;
  if (data && mode.slow) return setTimeout(() => r.end(body), mode.slow);
  r.end(body);
});
const sha = f => new Promise(ok => { const h = crypto.createHash('sha256'); fs.createReadStream(f).on('data', d => h.update(d)).on('end', () => ok(h.digest('hex'))); });

(async () => {
  await new Promise(ok => server.listen(0, ok));
  const url = `http://localhost:${server.address().port}/`;
  const browser = await chromium.launch();
  let bad = 0;
  const open = async (dir, m = {}, extra = {}) => {
    root = dir; mode = m; sent = hits = 0;
    const ctx = await browser.newContext({ viewport: { width: 360, height: 740 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, acceptDownloads: true, ...extra });
    const page = await ctx.newPage();
    page.on('pageerror', e => { bad++; console.log('PAGE ERROR', e); });
    await page.goto(url);
    await page.waitForSelector('#main:visible');
    return page;
  };
  const title = async (page, re, timeout = 30000) => {
    await page.waitForFunction(s => new RegExp(s).test(document.getElementById('title').textContent), re, { timeout });
    return page.textContent('#title') ;
  };
  const save = async (page, want, timeout) => {
    await title(page, 'ready', timeout);
    const [d] = await Promise.all([page.waitForEvent('download', { timeout: 120000 }), page.tap('#main')]);
    const same = await sha(await d.path()) === await sha(want);
    if (!same) throw new Error('output differs');
    await d.path().then(p => fs.unlinkSync(p));
    return `identical, ${d.suggestedFilename()}, downloaded ${sent.toLocaleString()} bytes in ${hits} requests`;
  };
  const test = async (name, job) => {
    const t = Date.now();
    try { console.log('PASS', name, '-', await job(), `(${((Date.now() - t) / 1000).toFixed(1)}s)`); }
    catch (e) { bad++; console.log('FAIL', name, '-', e.message); }
    for (const c of browser.contexts()) await c.close();
  };
  const update = async (page, file) => { await page.setInputFiles('#file', A(file)); await title(page, '^Update', 120000); const t = await page.textContent('#text'); await page.tap('#main'); return t; };

  if (!rest.includes('--only')) {
    await test('delta (stored/deflated, renamed, partial big entry)', async () => { const p = await open(small); const t = await update(p, 'old.apk'); return await save(p, A('new.apk')) + ' | ' + t; });
    await test('delta, server ignores Range', async () => { const p = await open(small, { noRange: 1 }); await update(p, 'old.apk'); return save(p, A('new.apk')); });
    await test('nothing in common', async () => { const p = await open(small); const t = await update(p, 'nothing-common.apk'); return await save(p, A('new.apk')) + ' | ' + t; });
    await test('full download without old file', async () => { const p = await open(small); await p.tap('#other'); await title(p, 'full'); await p.tap('#main'); return save(p, A('new.apk')); });
    for (const [f, re] of [['photo.jpg', 'isn’t an app'], ['plain.zip', 'isn’t an app'], ['empty.apk', 'isn’t an app'], ['cut.apk', 'incomplete'], ['otherapp.apk', 'different app'],
      ['othercert.apk', 'can’t be updated'], ['unsigned.apk', 'can’t be updated'], ['new.apk', 'already have the newest'], ['newer.apk', 'is newer']])
      await test('refuses ' + f, async () => { const p = await open(small); await p.setInputFiles('#file', A(f)); const t = await title(p, re); if (hits) throw new Error('downloaded something'); return t + ' | ' + await p.textContent('#text'); });
    await test('pick a wrong file, then the right one', async () => { const p = await open(small); await p.setInputFiles('#file', A('photo.jpg')); await title(p, 'isn’t'); await update(p, 'old.apk'); return save(p, A('new.apk')); });
    await test('corrupt once, recovers', async () => { const p = await open(small, { corrupt: 1 }); await update(p, 'old.apk'); return save(p, A('new.apk')); });
    await test('corrupt always, refused; fixed, Try again works', async () => { const p = await open(small, { corrupt: 1e9 }); await update(p, 'old.apk'); const t = await title(p, 'damaged'); mode = {}; await p.tap('#main'); return t + ' | ' + await save(p, A('new.apk')); });
    await test('4 dropped connections, recovers', async () => { const p = await open(small, { drop: 4 }); await update(p, 'old.apk'); return save(p, A('new.apk')); });
    await test('server down, message, Try again works', async () => { const p = await open(small, { down: 1 }); await update(p, 'old.apk'); const t = await title(p, 'download stopped', 60000); mode = {}; await p.tap('#main'); return t + ' | ' + await save(p, A('new.apk')); });
    await test('data replaced by a newer release (404)', async () => { const p = await open(small, { gone: 1 }); await update(p, 'old.apk'); return title(p, 'newer update'); });
  }
  const b = rest.indexOf('--big');
  if (b >= 0) {
    await test('FULL SIZE delta', async () => { const p = await open(rest[b + 1]); const t0 = Date.now(); const t = await update(p, 'big-old.apk'); const c = (Date.now() - t0) / 1000; return await save(p, rest[b + 2], 600000) + ` | check took ${c}s | ` + t; });
    await test('FULL SIZE full download', async () => { const p = await open(rest[b + 1]); await p.tap('#other'); await p.tap('#main'); return save(p, rest[b + 2], 600000); });
  }
  const s = rest.indexOf('--shots');
  if (s >= 0) for (const colorScheme of ['light', 'dark']) {
    const [dir, site] = rest.slice(s + 1), p = await open(site, {}, { colorScheme });
    const shot = async n => { console.log(await p.evaluate(() => document.documentElement.scrollWidth), n); await p.screenshot({ path: `${dir}/${colorScheme}-${n}.png` }); };
    await shot('1-home');
    await p.setInputFiles('#file', A('othercert.apk')); await title(p, 'can’t'); await shot('5-wrong-key');
    await p.setInputFiles('#file', A('big-old.apk')); await title(p, '^Update', 120000); await shot('2-found');
    mode = { slow: 1500 }; await p.tap('#main'); await p.waitForTimeout(2200); await shot('3-downloading'); mode = {};
    await title(p, 'ready', 300000); await shot('4-ready');
    await p.context().close();
  }
  await browser.close(); server.close();
  console.log(bad ? bad + ' FAILED' : 'ALL PASSED');
  process.exit(bad ? 1 : 0);
})();
