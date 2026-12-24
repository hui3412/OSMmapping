#!/usr/bin/env python3
"""Turn a signed APK into a static delta-update site.

    python3 make_update.py NEW.apk OUTDIR [--version-name NAME] [--force]

OUTDIR gets index.html, app.js, manifest.json, .nojekyll and data/*.bin.
Standard library only. The finished site is read back and must rebuild the
exact APK, otherwise the tool exits with an error.

manifest.json
  packs    [path, size]
  chunks   [sha256 of the original bytes, length, pack, offset, stored length, 1 if deflated]
  entries  [name, zip method, crc32, uncompressed size, compressed size]
  segments [chunk, entry, offset in entry data]            part of a zip entry
           [chunk, -1, anchor entry, offset from its local header]   glue
Segments in order are the APK, byte for byte.
"""
import argparse, hashlib, json, mmap, os, shutil, struct, sys, zipfile, zlib

CHUNK = 8 << 20         # largest piece of an entry
MIN_ENTRY = 4096        # smaller entries travel inside glue
GLUE = 64 << 10         # glue is cut at the first zip header after this size
ALONE = 1 << 20         # chunks this big get a file of their own
PACK = 4 << 20          # small chunks are bundled up to this size
MAX_FILE, MAX_SITE, MAX_FILES = 95_000_000, 1_000_000_000, 3000
HERE = os.path.dirname(os.path.abspath(__file__))


def die(msg):
    sys.exit("error: " + msg)


def signing_certs(buf, cd):
    """sha256 of the signer certificates: v3.1/v3 if present, else v2."""
    if buf[cd - 16:cd] != b"APK Sig Block 42":
        return []
    size = struct.unpack_from("<Q", buf, cd - 24)[0]
    pos, end, blocks = cd - size, cd - 24, {}
    while pos < end:
        n, ident = struct.unpack_from("<QI", buf, pos)
        blocks[ident] = buf[pos + 12:pos + 8 + n]
        pos += 8 + n

    def lp(b):
        out, p = [], 0
        while p + 4 <= len(b):
            n = struct.unpack_from("<I", b, p)[0]
            out.append(b[p + 4:p + 4 + n])
            p += 4 + n
        return out

    for ident in (0x1B93AD61, 0xF05368C0, 0x7109871A):
        if ident in blocks:
            certs = []
            for signer in lp(lp(blocks[ident])[0]):
                n = struct.unpack_from("<I", signer)[0]
                certs.append(hashlib.sha256(lp(lp(signer[4:4 + n])[1])[0]).hexdigest())
            return certs
    return []


def read_manifest(b):
    """package, versionCode, versionName from a binary AndroidManifest.xml."""
    strings, ids, pos = [], [], 8
    while pos < len(b):
        kind, head, size = struct.unpack_from("<HHI", b, pos)
        if kind == 1:
            count, _, flags, start = struct.unpack_from("<4I", b, pos + 8)
            for off in struct.unpack_from(f"<{count}I", b, pos + head):
                p = pos + start + off
                if flags & 0x100:
                    p += 2 if b[p] & 0x80 else 1
                    n = b[p]
                    p += 1
                    if n & 0x80:
                        n = (n & 0x7F) << 8 | b[p]
                        p += 1
                    strings.append(b[p:p + n].decode("utf-8", "replace"))
                else:
                    n = struct.unpack_from("<H", b, p)[0]
                    p += 2
                    if n & 0x8000:
                        n = (n & 0x7FFF) << 16 | struct.unpack_from("<H", b, p)[0]
                        p += 2
                    strings.append(b[p:p + 2 * n].decode("utf-16-le", "replace"))
        elif kind == 0x180:
            ids = struct.unpack_from(f"<{(size - head) // 4}I", b, pos + head)
        elif kind == 0x102:
            ext = pos + head
            start, step, count = struct.unpack_from("<3H", b, ext + 8)
            out = {}
            for i in range(count):
                _, name, _, _, typ, data = struct.unpack_from("<IIIHxBI", b, ext + start + i * step)
                key = ids[name] if name < len(ids) else strings[name]
                out[key] = strings[data] if typ == 3 else data
            return out.get("package"), out.get(0x0101021B), out.get(0x0101021C)
        pos += size
    die("AndroidManifest.xml has no root element")


class Site:
    def __init__(self, out):
        self.out, self.packs, self.chunks, self.index = out, [], [], {}
        self.open = {"glue": [], "data": []}
        shutil.rmtree(os.path.join(out, "data"), ignore_errors=True)
        os.makedirs(os.path.join(out, "data"))

    def add(self, raw, kind, try_deflate):
        sha = hashlib.sha256(raw).hexdigest()
        if sha in self.index:
            return self.index[sha]
        body, flag = raw, 0
        if try_deflate:
            z = zlib.compressobj(9, zlib.DEFLATED, -15)
            small = z.compress(raw) + z.flush()
            if len(small) < len(raw) * 0.97:
                body, flag = small, 1
        ci = self.index[sha] = len(self.chunks)
        self.chunks.append([sha, len(raw), -1, 0, len(body), flag])
        if len(body) >= ALONE:
            self.write([(ci, body)])
        else:
            group = self.open[kind]
            if sum(len(b) for _, b in group) + len(body) > PACK:
                self.flush(kind)
                group = self.open[kind]
            group.append((ci, body))
        return ci

    def flush(self, kind):
        if self.open[kind]:
            self.write(self.open[kind])
            self.open[kind] = []

    def write(self, group):
        off = 0
        for ci, body in group:
            self.chunks[ci][2:4] = [len(self.packs), off]
            off += len(body)
        data = b"".join(b for _, b in group)
        name = f"data/{hashlib.sha256(data).hexdigest()[:32]}.bin"
        with open(os.path.join(self.out, name), "wb") as f:
            f.write(data)
        self.packs.append([name, len(data)])


def main():
    ap = argparse.ArgumentParser(description="Build the static delta-update site for an APK.")
    ap.add_argument("apk")
    ap.add_argument("outdir")
    ap.add_argument("--version-name", help="text shown on the page (default: read from the APK)")
    ap.add_argument("--force", action="store_true",
                    help="allow a different app, signer or lower version than the site already in OUTDIR")
    a = ap.parse_args()

    f = open(a.apk, "rb")
    buf = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
    z = zipfile.ZipFile(a.apk)
    infos = sorted(z.infolist(), key=lambda i: i.header_offset)
    package, code, name = read_manifest(z.read("AndroidManifest.xml"))
    certs = signing_certs(buf, z.start_dir)
    if not certs:
        die("this APK has no v2/v3 signature")
    whole = hashlib.sha256(buf).hexdigest()

    old_path = os.path.join(a.outdir, "manifest.json")
    if os.path.exists(old_path):
        old = json.load(open(old_path))
        for what, was, now in (("package", old["package"], package), ("signing certificate", old["certs"], certs)):
            if was != now and not a.force:
                die(f"{what} changed from {was} to {now}; phones could not update. Use --force if intended")
        if code < old["versionCode"] and not a.force:
            die(f"version {code} is lower than the published {old['versionCode']}. Use --force if intended")
    elif os.path.isdir(a.outdir) and os.listdir(a.outdir):
        die(f"{a.outdir} is not empty and is not an update site")

    site, entries, segments, entry_no = Site(a.outdir), [], [], {}

    def entry(i):
        if i.header_offset not in entry_no:
            entry_no[i.header_offset] = len(entries)
            entries.append([i.filename, i.compress_type, i.CRC, i.file_size, i.compress_size])
        return entry_no[i.header_offset]

    pos, anchor = 0, infos[0]       # everything before pos is already in segments

    def glue(end, first):
        nonlocal pos
        if end > pos:
            segments.append([site.add(buf[pos:end], "glue", True), -1, entry(first), pos - first.header_offset])
            pos = end

    for i in infos:
        h = i.header_offset
        if h < pos and anchor is not i:
            die(f"overlapping zip entries at {i.filename}")
        if h - pos >= GLUE:
            glue(h, anchor)
        if h - pos < 32:            # glue starts here, give or take padding
            anchor = i
        nlen, xlen = struct.unpack_from("<HH", buf, h + 26)
        start = h + 30 + nlen + xlen
        if i.compress_size > MIN_ENTRY:
            glue(start, anchor)
            for off in range(0, i.compress_size, CHUNK):
                n = min(CHUNK, i.compress_size - off)
                ci = site.add(buf[start + off:start + off + n], "data", i.compress_type == 0)
                segments.append([ci, entry(i), off])
            pos = start + i.compress_size
            anchor = i
    glue(z.start_dir, anchor)       # last entries, signing block
    glue(len(buf), infos[-1])       # central directory
    site.flush("glue")
    site.flush("data")

    manifest = dict(format=1, package=package, versionCode=code, versionName=a.version_name or name or str(code),
                    size=len(buf), sha256=whole, certs=certs,
                    packs=site.packs, chunks=site.chunks, entries=entries, segments=segments)
    with open(old_path, "w") as out:
        json.dump(manifest, out, separators=(",", ":"))
    for n in ("index.html", "app.js"):
        shutil.copyfile(os.path.join(HERE, "web", n), os.path.join(a.outdir, n))
    open(os.path.join(a.outdir, ".nojekyll"), "w").close()

    # Rebuild from what was written, exactly as a browser with no old file would.
    m = json.load(open(old_path))
    check, total = hashlib.sha256(), 0
    for s in m["segments"]:
        sha, length, pack, off, stored, deflated = m["chunks"][s[0]]
        with open(os.path.join(a.outdir, m["packs"][pack][0]), "rb") as p:
            p.seek(off)
            raw = p.read(stored)
        if deflated:
            raw = zlib.decompress(raw, -15)
        if len(raw) != length or hashlib.sha256(raw).hexdigest() != sha:
            die("self-check failed: bad chunk")
        check.update(raw)
        total += len(raw)
    if check.hexdigest() != whole or total != len(buf):
        die("self-check failed: rebuilt APK differs")

    sizes = [os.path.getsize(os.path.join(d, n)) for d, _, names in os.walk(a.outdir)
             if ".git" not in d.split(os.sep) for n in names]
    print(f"{package} {code} ({manifest['versionName']})  {len(buf):,} bytes")
    print(f"apk sha256   {whole}\ncert sha256  {', '.join(certs)}")
    print(f"site         {sum(sizes):,} bytes in {len(sizes)} files, largest {max(sizes):,}")
    print(f"segments     {len(segments)}, chunks {len(site.chunks)}; self-check passed")
    if max(sizes) > MAX_FILE or sum(sizes) > MAX_SITE or len(sizes) > MAX_FILES:
        die("site is over the GitHub Pages limits; do not publish")


main()
