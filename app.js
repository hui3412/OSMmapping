'use strict';
// Rebuilds the new APK from pieces of the old one plus the missing pieces from
// data/. See make_update.py for the manifest format.

const $ = id => document.getElementById(id);
const MIME = 'application/vnd.android.package-archive';
const GAP = 32 << 10;       // read over holes smaller than this in one request
const REQUEST = 8 << 20;    // aim for requests of at most this size
const TRIES = 5;
const STALL = 30000;        // give up on a silent connection after this

let M;                      // manifest
let have;                   // chunk number -> verified Blob
let busy = false;

/* ---------- screen ---------- */

const mb = n => n < 1e5 ? 'less than 0.1 MB' : n < 1e7 ? (n / 1e6).toFixed(1) + ' MB' : Math.round(n / 1e6) + ' MB';

function show({ title, text = '', bad = false, steps, bar = false, main, other }) {
  $('title').textContent = title;
  $('title').className = bad ? 'bad' : '';
  $('text').textContent = text;
  $('steps').hidden = !steps;
  $('steps').replaceChildren(...(steps || []).map(s => {
    const li = document.createElement('li');
    li.textContent = s;
    return li;
  }));
  $('bar').hidden = !bar;
  if (bar) progress(0);
  for (const [id, action] of [['main', main], ['other', other]]) {
    $(id).hidden = !action;
    $(id).textContent = action ? action[0] : '';
    $(id).onclick = action ? action[1] : null;
  }
}

function progress(part, text) {
  const p = Math.max(0, Math.min(1, part || 0));
  $('bar').firstElementChild.style.transform = `scaleX(${p})`;
  $('bar').setAttribute('aria-valuenow', Math.floor(p * 100));
  if (text) $('text').textContent = text;
}

const choose = () => { $('file').value = ''; $('file').click(); };
const CHOOSE = ['Choose old app file', choose];
const NO_FILE = ['I don’t have the old file', () => offerFull()];

function home() {
  show({
    title: 'Choose your old app file',
    text: 'Version 5668 or newer? Update inside the app instead: Settings > About. Otherwise choose the .apk file you installed last time, usually in Downloads. Only what changed is downloaded.',
    main: CHOOSE, other: NO_FILE,
  });
}

// An error whose message is meant for the person using the page.
class Stop extends Error {
  constructor(title, text, options = {}) { super(title); this.view = { title, text, bad: true, ...options }; }
}

async function run(job) {
  if (busy) return;
  busy = true;
  let lock;
  const stayOn = async () => {
    if (document.hidden) return;
    try { lock = await navigator.wakeLock.request('screen'); } catch { /* optional */ }
    if (!busy && lock) lock.release().catch(() => {});
  };
  // Chrome lets the screen turn off again once another app was opened
  document.addEventListener('visibilitychange', stayOn);
  await stayOn();
  try {
    await job();
  } catch (e) {
    console.error(e);
    if (e instanceof Stop) show({ main: CHOOSE, other: NO_FILE, ...e.view });
    else show({
      title: 'Something went wrong', bad: true,
      text: e && e.name === 'NotReadableError'
        ? 'A file could not be read. Check that your phone has free space and that the old file has not moved, then try again.'
        : 'Please try again.',
      main: ['Try again', () => run(job)], other: ['Start over', home],
    });
  } finally {
    busy = false;
    document.removeEventListener('visibilitychange', stayOn);
    if (lock) lock.release().catch(() => {});
  }
}

/* ---------- reading the old APK ---------- */

const bytes = async (blob, from, to) => new Uint8Array(await blob.slice(from, to).arrayBuffer());
const view = b => new DataView(b.buffer, b.byteOffset, b.byteLength);
const utf8 = new TextDecoder();

async function sha256(data) {
  const d = new Uint8Array(await crypto.subtle.digest('SHA-256', data));
  return Array.from(d, x => x.toString(16).padStart(2, '0')).join('');
}

const inflater = blob => blob.stream().pipeThrough(new DecompressionStream('deflate-raw'));
const inflate = async blob => new Uint8Array(await new Response(inflater(blob)).arrayBuffer());

const NOT_APK = () => new Stop('That isn’t an app file', 'Choose the Local Map file that ends in .apk.');
const BROKEN = () => new Stop('That file is incomplete', 'It may not have finished downloading. Choose another copy if you have one.');

async function openZip(file) {
  if (file.size < 22) throw NOT_APK();
  const magic = view(await bytes(file, 0, 4)).getUint32(0, true);
  if (magic !== 0x04034b50) throw NOT_APK();
  const tail = await bytes(file, Math.max(0, file.size - 65557), file.size);
  const t = view(tail);
  let e = tail.length - 22;
  while (e >= 0 && !(t.getUint32(e, true) === 0x06054b50 && e + 22 + t.getUint16(e + 20, true) === tail.length)) e--;
  if (e < 0) throw BROKEN();
  const count = t.getUint16(e + 10, true), size = t.getUint32(e + 12, true), cd = t.getUint32(e + 16, true);
  if (cd + size > file.size) throw BROKEN();
  const dir = await bytes(file, cd, cd + size), d = view(dir), entries = [];
  for (let p = 0; p + 46 <= dir.length && entries.length < count;) {
    if (d.getUint32(p, true) !== 0x02014b50) throw BROKEN();
    const n = d.getUint16(p + 28, true);
    entries.push({
      name: utf8.decode(dir.subarray(p + 46, p + 46 + n)),
      method: d.getUint16(p + 10, true), crc: d.getUint32(p + 16, true),
      csize: d.getUint32(p + 20, true), usize: d.getUint32(p + 24, true), header: d.getUint32(p + 42, true),
    });
    p += 46 + n + d.getUint16(p + 30, true) + d.getUint16(p + 32, true);
  }
  return { file, cd, entries };
}

async function dataStart(file, entry) {
  const h = await bytes(file, entry.header, entry.header + 30);
  if (h.length < 30 || view(h).getUint32(0, true) !== 0x04034b50) return -1;
  return entry.header + 30 + view(h).getUint16(26, true) + view(h).getUint16(28, true);
}

// package and versionCode from binary XML
function parseManifest(b) {
  const d = view(b), strings = [];
  let ids = [];
  for (let pos = 8; pos + 8 <= b.length;) {
    const kind = d.getUint16(pos, true), head = d.getUint16(pos + 2, true), size = d.getUint32(pos + 4, true);
    if (size < 8) break;
    if (kind === 1) {
      const count = d.getUint32(pos + 8, true), flags = d.getUint32(pos + 16, true), start = d.getUint32(pos + 20, true);
      for (let i = 0; i < count; i++) {
        let p = pos + start + d.getUint32(pos + head + 4 * i, true), n;
        if (flags & 0x100) {
          p += b[p] & 0x80 ? 2 : 1;
          n = b[p++];
          if (n & 0x80) n = (n & 0x7f) << 8 | b[p++];
          strings.push(utf8.decode(b.subarray(p, p + n)));
        } else {
          n = d.getUint16(p, true); p += 2;
          if (n & 0x8000) { n = (n & 0x7fff) * 65536 + d.getUint16(p, true); p += 2; }
          strings.push(new TextDecoder('utf-16le').decode(b.subarray(p, p + 2 * n)));
        }
      }
    } else if (kind === 0x180) {
      for (let p = pos + head; p < pos + size; p += 4) ids.push(d.getUint32(p, true));
    } else if (kind === 0x102) {
      const ext = pos + head, start = d.getUint16(ext + 8, true), step = d.getUint16(ext + 10, true);
      const out = {};
      for (let i = 0; i < d.getUint16(ext + 12, true); i++) {
        const p = ext + start + i * step, name = d.getUint32(p + 4, true), data = d.getUint32(p + 16, true);
        if (strings[name] === 'package') out.package = strings[data];
        if (ids[name] === 0x0101021b) out.versionCode = data;
      }
      return out;
    }
    pos += size;
  }
  return {};
}

// sha256 of the signer certificates: v3.1/v3 if present, else v2
async function signingCerts({ file, cd }) {
  if (cd < 32) return [];
  const foot = await bytes(file, cd - 24, cd);
  if (utf8.decode(foot.subarray(8)) !== 'APK Sig Block 42') return [];
  const size = Number(view(foot).getBigUint64(0, true));
  if (size > cd || size > 64 << 20) return [];
  const block = await bytes(file, cd - size, cd - 24), d = view(block), found = new Map();
  for (let p = 0; p + 12 <= block.length;) {
    const n = Number(d.getBigUint64(p, true));
    if (n < 4 || p + 8 + n > block.length) return [];
    found.set(d.getUint32(p + 8, true), block.subarray(p + 12, p + 8 + n));
    p += 8 + n;
  }
  const parts = b => {
    const out = [];
    for (let p = 0; p + 4 <= b.length;) {
      const n = view(b).getUint32(p, true);
      out.push(b.subarray(p + 4, p + 4 + n));
      p += 4 + n;
    }
    return out;
  };
  for (const id of [0x1b93ad61, 0xf05368c0, 0x7109871a]) {
    if (!found.has(id)) continue;
    try {
      return await Promise.all(parts(parts(found.get(id))[0]).map(signer => sha256(parts(parts(parts(signer)[0])[1])[0])));
    } catch { return []; }
  }
  return [];
}

async function identify(zip) {
  const x = zip.entries.find(e => e.name === 'AndroidManifest.xml');
  if (!x) throw NOT_APK();
  let info = {};
  try {
    const at = await dataStart(zip.file, x), raw = zip.file.slice(at, at + x.csize);
    info = parseManifest(x.method === 8 ? await inflate(raw) : await bytes(raw, 0, raw.size));
  } catch (e) {
    if (e.name === 'NotReadableError') throw e;
  }
  if (!info.package) throw BROKEN();
  if (info.package !== M.package) throw new Stop('That’s a different app', `This file is ${info.package}. Choose the Local Map file.`);
  const certs = await signingCerts(zip);
  if (!certs.length) throw new Stop('This file can’t be updated', 'Its signature could not be read, so we can’t tell if the update would install. Nothing was downloaded.');
  if (certs.slice().sort().join() !== M.certs.slice().sort().join()) {
    throw new Stop('This file can’t be updated', 'It was signed with a different key, so your phone would refuse this update. Nothing was downloaded. Don’t uninstall the app, or you may lose your saved places and maps.', { other: null });
  }
  if (info.versionCode === M.versionCode) throw new Stop('You already have the newest version', `This file is version ${M.versionCode}. There is nothing to download.`, { bad: false, main: ['Choose another file', choose], other: null });
  if (info.versionCode > M.versionCode) throw new Stop('Your version is newer', `This file is version ${info.versionCode}. This page has version ${M.versionCode}.`, { bad: false, main: ['Choose another file', choose], other: null });
  return info.versionCode;
}

/* ---------- matching ---------- */

async function match(zip) {
  const { file, entries } = zip;
  const byName = new Map(), byContent = new Map();
  const content = (crc, usize) => crc + ':' + usize;
  for (const e of entries) {
    byName.set(e.name, e);
    const k = content(e.crc, e.usize);
    if (!byContent.has(k)) byContent.set(k, []);
    byContent.get(k).push(e);
  }
  const pieces = M.entries.map(() => []);
  const glue = [];
  for (const [chunk, entry, a, b] of M.segments) {
    if (entry >= 0) pieces[entry].push({ chunk, off: a });
    else glue.push({ chunk, anchor: a, off: b });
  }

  // What to compare. A CRC match only suggests where to look; sha256 decides.
  const raw = [], packed = [];
  M.entries.forEach(([name, method, crc, usize, csize], i) => {
    if (!pieces[i].length) return;
    const same = (byContent.get(content(crc, usize)) || []).slice().sort((x, y) => (y.name === name) - (x.name === name));
    const direct = same.find(e => e.method === method && e.csize === csize);
    const deflated = method === 0 && same.find(e => e.method === 8);
    const named = byName.get(name);
    if (direct) raw.push({ old: direct, list: pieces[i], size: csize });
    else if (deflated) packed.push({ old: deflated, list: pieces[i], size: usize });
    // A changed big file can still share whole chunks with its old self.
    else if (named && named.method === method && pieces[i].length > 1) raw.push({ old: named, list: pieces[i], size: csize });
  });
  const total = raw.concat(packed).reduce((n, j) => n + j.size, 0) || 1;
  let done = 0;
  const step = n => { done += n; progress(done / total, `${Math.min(100, Math.floor(done / total * 100))}% checked`); };

  const compare = async (chunk, from) => {
    const [sha, len] = M.chunks[chunk];
    if (have.has(chunk) || from < 0 || from + len > zip.cd) return;
    const part = file.slice(from, from + len);
    if (await sha256(await part.arrayBuffer()) === sha) have.set(chunk, part);
  };

  for (const { old, list } of raw) {
    const at = await dataStart(file, old);
    for (const { chunk, off } of list) {
      if (at >= 0 && off + M.chunks[chunk][1] <= old.csize) await compare(chunk, at + off);
      step(M.chunks[chunk][1]);
    }
  }
  for (const { old, list } of packed) {
    const at = await dataStart(file, old);
    try {
      if (at >= 0) await unpack(file.slice(at, at + old.csize), list, step);
    } catch (e) {
      if (e.name === 'NotReadableError') throw e;     // otherwise damaged data: download it
    }
  }
  for (const { chunk, anchor, off } of glue) {
    const old = byName.get(M.entries[anchor][0]);
    if (old && M.chunks[chunk][1] >= 1024) await compare(chunk, old.header + off);
  }
}

// Inflate one old entry a chunk at a time and keep the chunks that match.
async function unpack(blob, list, step) {
  const reader = inflater(blob).getReader();
  let i = 0, buf = null, fill = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) return;
    for (let p = 0; p < value.length;) {
      if (i === list.length) { await reader.cancel(); return; }
      const [sha, len] = M.chunks[list[i].chunk];
      buf = buf || new Uint8Array(len);
      const n = Math.min(len - fill, value.length - p);
      buf.set(value.subarray(p, p + n), fill);
      p += n; fill += n;
      if (fill === len) {
        if (!have.has(list[i].chunk) && await sha256(buf) === sha) have.set(list[i].chunk, new Blob([buf]));
        step(len);
        i++; buf = null; fill = 0;
      }
    }
  }
}

/* ---------- downloading ---------- */

// Group the missing chunks into byte ranges of the pack files.
function plan() {
  const missing = M.chunks.map((c, i) => i).filter(i => !have.has(i))
    .sort((a, b) => M.chunks[a][2] - M.chunks[b][2] || M.chunks[a][3] - M.chunks[b][3]);
  const jobs = [];
  for (const i of missing) {
    const [, , pack, off, len] = M.chunks[i], last = jobs[jobs.length - 1];
    if (last && last.pack === pack && off - last.end <= GAP && off + len - last.start <= REQUEST) {
      last.end = off + len;
      last.chunks.push(i);
    } else jobs.push({ pack, start: off, end: off + len, chunks: [i] });
  }
  return jobs;
}

const wait = ms => new Promise(done => {
  const timer = setTimeout(done, ms);
  addEventListener('online', () => { clearTimeout(timer); done(); }, { once: true });
});

async function fetchRange({ pack, start, end }, attempt, got) {
  const [url, size] = M.packs[pack], whole = start === 0 && end === size;
  const abort = new AbortController();
  let timer;
  const alive = () => { clearTimeout(timer); timer = setTimeout(() => abort.abort(), STALL); };
  alive();
  try {
    const r = await fetch(url, {
      signal: abort.signal,
      cache: attempt ? 'reload' : 'default',
      headers: whole ? {} : { Range: `bytes=${start}-${end - 1}` },
    });
    if (r.status === 404) throw new Stop('A newer update was just posted', 'Reload the page and choose your file again.', { main: ['Reload', () => location.reload()], other: null });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    let skip = r.status === 206 ? 0 : start;    // the server may ignore Range
    const out = new Uint8Array(end - start);
    let fill = 0;
    const reader = r.body.getReader();
    while (fill < out.length) {
      const { value, done } = await reader.read();
      if (done) throw new Error('short response');
      alive();
      const part = value.subarray(Math.min(skip, value.length));
      skip -= value.length - part.length;
      const use = part.subarray(0, out.length - fill);
      out.set(use, fill);
      fill += use.length;
      got(use.length);
    }
    reader.cancel().catch(() => {});
    return out;
  } finally {
    clearTimeout(timer);
  }
}

async function download(title) {
  const jobs = plan(), total = jobs.reduce((n, j) => n + j.end - j.start, 0);
  let done = 0, failed = null;
  const draw = () => progress(done / total, `${mb(done)} of ${mb(total)}`);

  async function one(job) {
    let damaged = false;
    for (let attempt = 0; attempt < TRIES && !failed; attempt++) {
      let mine = 0;
      try {
        const data = await fetchRange(job, attempt, n => { mine += n; done += n; draw(); });
        damaged = true;
        for (const i of job.chunks) {
          if (have.has(i)) continue;
          const [sha, len, , off, stored, deflated] = M.chunks[i];
          let part = data.subarray(off - job.start, off - job.start + stored);
          if (deflated) part = await inflate(new Blob([part]));
          if (part.length !== len || await sha256(part) !== sha) throw new Error('chunk ' + i + ' does not match its sha256');
          have.set(i, new Blob([part]));
        }
        return;
      } catch (e) {
        console.warn('attempt', attempt + 1, e);
        done -= mine;
        draw();
        if (e instanceof Stop) throw e;
        if (damaged && attempt >= 2) break;     // asking again will not help
        if (attempt < TRIES - 1) {
          $('title').textContent = damaged ? 'Checking a part again…' : 'Waiting for the internet…';
          await wait(1000 * 2 ** attempt);
          $('title').textContent = title;
        }
      }
    }
    if (failed) return;
    const retry = { main: ['Try again', () => run(() => build())], other: ['Start over', home] };
    throw damaged
      ? new Stop('Part of the update is damaged', 'The copy on the server didn’t pass its check, so no file was made. Please try again later.', retry)
      : new Stop('The download stopped', 'Check your internet connection. It will carry on from where it stopped.', retry);
  }

  const queue = jobs.slice();
  await Promise.all([0, 1, 2].map(async () => {
    try {
      while (queue.length && !failed) await one(queue.shift());
    } catch (e) { failed = failed || e; }
  }));
  if (failed) throw failed;
}

async function build(title = 'Downloading…') {
  show({ title, text: 'Keep this page open.', bar: true });
  await download(title);

  show({ title: 'Final check…', text: 'Keep this page open.', bar: true });
  // Neighbouring segments may be separate slices of the old file; Blob keeps
  // them as references, so the unchanged parts are never copied.
  const apk = new Blob(M.segments.map(s => have.get(s[0])), { type: MIME });
  let pos = 0;
  for (const [chunk] of M.segments) {
    const [sha, len] = M.chunks[chunk];
    if (await sha256(await apk.slice(pos, pos + len).arrayBuffer()) !== sha) throw new Error('final check failed at byte ' + pos);
    pos += len;
    progress(pos / M.size, `${Math.floor(pos / M.size * 100)}% checked`);
  }
  if (pos !== M.size || apk.size !== M.size) throw new Error('wrong final size');

  const url = URL.createObjectURL(apk), name = `Local-Map-${M.versionCode}.apk`;
  const save = () => {
    const a = document.createElement('a');
    a.href = url;
    a.download = name;
    document.body.append(a);
    a.click();
    a.remove();
  };
  show({
    title: 'Your new app is saved',
    text: `It’s checked and complete (${mb(M.size)}). If nothing was saved, tap Download again.`,
    steps: ['Open the file and tap Update. Don’t uninstall the old app.', `Keep ${name} for next time.`],
    main: ['Download again', save],
  });
  save();
}

/* ---------- flow ---------- */

// Without the old file everything is downloaded, so ask first.
function offerFull() {
  have = new Map();
  const size = plan().reduce((n, j) => n + j.end - j.start, 0);
  const start = [`Get update · ${mb(size)}`, () => run(() => build())];
  // The new file, plus the pieces Chrome keeps until it is saved.
  const temp = M.chunks.reduce((n, c, i) => n + (have.has(i) ? 0 : c[1]), 0);
  const room = `Keep about ${mb(M.size + temp)} of space free.`;
  show({ title: 'Download the full app', text: `This downloads ${mb(size)}, so use Wi-Fi. ${room}`, main: start, other: ['Back', home] });
}

async function check(file) {
  show({ title: 'Checking your file…', text: 'Nothing is uploaded.', bar: true });
  have = new Map();
  const zip = await openZip(file);
  const from = await identify(zip);
  await match(zip);
  await build(`Updating ${from} to ${M.versionCode}`);   // no more taps needed from here
}

$('file').addEventListener('change', () => {
  const file = $('file').files[0];
  if (file) run(() => check(file));
});
addEventListener('beforeunload', e => { if (busy) e.preventDefault(); });

async function start() {
  show({ title: 'Loading…' });
  try {
    if (!crypto.subtle) throw 0;
    new DecompressionStream('deflate-raw');
  } catch {
    show({ title: 'Please update Chrome', text: 'This page needs a recent version of Chrome.', bad: true });
    return;
  }
  try {
    const r = await fetch('manifest.json', { cache: 'no-cache' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    M = await r.json();
    $('version').textContent = `Version ${M.versionCode}`;
    home();
  } catch (e) {
    console.error(e);
    show({ title: 'Can’t load the update', text: 'Check your internet connection and try again.', bad: true, main: ['Try again', start] });
  }
}
start();
