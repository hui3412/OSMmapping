"""Make test APKs. usage: make_apks.py REAL.apk WORKDIR [--big]
Reuses the binary AndroidManifest of REAL.apk with a patched versionCode."""
import os, random, struct, subprocess, sys, zipfile, zlib
real, work = sys.argv[1:3]
TOOLS = "/home/user/osmand-build/sdk/build-tools/36.0.0"
os.makedirs(work, exist_ok=True)
Z = zipfile.ZipFile(real)
MAN = Z.read("AndroidManifest.xml")
W = lambda n: os.path.join(work, n)


def manifest(code, package=None):
    real_code = 5661
    needle = struct.pack("<HBBI", 8, 0, 0x10, real_code)
    assert MAN.count(needle) == 1
    out = MAN.replace(needle, struct.pack("<HBBI", 8, 0, 0x10, code))
    if package:
        a, b = "com.localmap.navigation", package
        assert len(a) == len(b)
        for enc in ("utf-16-le", "utf-8"):
            out = out.replace(a.encode(enc), b.encode(enc))
    return out


def deflate(b, level=6):
    z = zlib.compressobj(level, zlib.DEFLATED, -15)
    return z.compress(b) + z.flush()


def write_zip(path, items, block=b""):
    """items: (name, method, raw data, crc, uncompressed size); block: signing block to insert"""
    cd, pos = [], 0
    with open(path, "wb") as f:
        for name, method, raw, crc, usize in items:
            n = name.encode()
            pad = -(pos + 30 + len(n)) % 4 if method == 0 else 0
            fields = (20, 0, method, 0, 0x5821, crc, len(raw), usize, len(n))
            f.write(struct.pack("<4s5H3I2H", b"PK\3\4", *fields, pad) + n + bytes(pad) + raw)
            cd.append(struct.pack("<4s6H3I5H2I", b"PK\1\2", 20, *fields, 0, 0, 0, 0, 0, pos) + n)
            pos += 30 + len(n) + pad + len(raw)
        c = b"".join(cd)
        f.write(block + c + struct.pack("<4s4H2IH", b"PK\5\6", 0, 0, len(cd), len(cd), len(c), pos + len(block), 0))


def item(name, data, method=8, level=6):
    return name, method, deflate(data, level) if method else data, zlib.crc32(data), len(data)


def key(name):
    if not os.path.exists(W(name + ".jks")):
        subprocess.run(["keytool", "-genkeypair", "-keystore", W(name + ".jks"), "-storepass", "android", "-keypass", "android",
                        "-alias", "k", "-keyalg", "RSA", "-keysize", "2048", "-validity", "9999", "-dname", "CN=Test " + name],
                       check=True, capture_output=True)


def sign(name, k):
    subprocess.run([TOOLS + "/apksigner", "sign", "--ks", W(k + ".jks"), "--ks-pass", "pass:android", "--min-sdk-version", "24",
                    "--v1-signing-enabled", "false", "--v4-signing-enabled", "false", W(name)], check=True, capture_output=True)


def signing_block():
    with open(real, "rb") as f:
        f.seek(Z.start_dir - 24)
        size = struct.unpack("<Q", f.read(8))[0]
        f.seek(Z.start_dir - size - 8)
        return f.read(size + 8)


def raw(i):
    with open(real, "rb") as f:
        f.seek(i.header_offset + 26)
        n, x = struct.unpack("<HH", f.read(4))
        f.seek(n + x, 1)
        return f.read(i.compress_size)


if "--big" in sys.argv:
    # 5660 look-alike: real 5661 with changes, carrying the real signing block
    # (the page reads the certificate; only Android checks the signature itself).
    changed = {"classes.dex", "classes36.dex", "classes37.dex", "classes38.dex", "resources.arsc", "assets/stm.bin"}
    recompress = {"lib/arm64-v8a/libc++_shared.so", "lib/arm64-v8a/libQt5Core.so", "lib/arm64-v8a/libonnxruntime.so"}
    items, small = [], 0
    for n, i in enumerate(sorted(Z.infolist(), key=lambda i: i.header_offset)):
        if i.filename == "AndroidManifest.xml":
            items.append(item(i.filename, manifest(5660), i.compress_type))
        elif i.filename in changed:
            d = bytearray(Z.read(i))
            d[len(d) // 2:len(d) // 2 + 50] = os.urandom(50)
            items.append(item(i.filename, bytes(d), i.compress_type))
        elif i.filename in recompress:
            items.append(item(i.filename, Z.read(i), 8))
        elif i.file_size < 4096 and n % 400 == 7:
            small += 1                      # entry that is new in 5661
        else:
            items.append((i.filename, i.compress_type, raw(i), i.CRC, i.file_size))
    write_zip(W("big-old.apk"), items, signing_block())
    print("big-old.apk: changed", len(changed), "stored->deflated", len(recompress), "missing small", small)
    sys.exit()

R = random.Random(1)
text = lambda n: "".join(R.choice("abcdefgh \n") for _ in range(n)).encode()
rnd = R.randbytes
key("A"); key("B")
big, lib, dex, model = rnd(20 << 20), text(9 << 20), text(3 << 20), rnd(5 << 20)
small = [(f"res/s{i}.xml", text(300 + i)) for i in range(900)]
stored_small = [(f"res/p{i}.png", rnd(301 + i)) for i in range(200)]


def build(name, code, k, old=False, package=None):
    b2, d2 = big, dex
    if old:
        b2 = bytearray(big); b2[9 << 20] ^= 1; b2 = bytes(b2)        # only the middle chunk differs
        d2 = b"x" + dex[1:]
    items = [item("AndroidManifest.xml", manifest(code, package)), item("classes.dex", d2)]
    items += [item(n, d) for n, d in (small[5:] if old else small)]
    items += [item(n, d, 0) for n, d in stored_small]
    items += [item("assets/big.bin", b2, 0),
              item("lib/arm64-v8a/libx.so", lib, 8 if old else 0),    # deflated before, stored now
              item("assets/old-name.bin" if old else "assets/new-name.bin", model, 0),
              item("assets/twin.bin", model, 0)]
    if not old:
        items.append(item("assets/added.bin", rnd(100000), 0))
    write_zip(W(name), items)
    if k: sign(name, k)


build("new.apk", 5661, "A")
build("old.apk", 5660, "A", old=True)
build("othercert.apk", 5660, "B", old=True)
build("unsigned.apk", 5660, None, old=True)
build("otherapp.apk", 5660, "A", old=True, package="com.example.navigations")
build("newer.apk", 5662, "A")
write_zip(W("nothing-common.apk"), [item("AndroidManifest.xml", manifest(5000)), item("x", rnd(9000))]); sign("nothing-common.apk", "A")
write_zip(W("plain.zip"), [item("hello.txt", b"hello")])
open(W("photo.jpg"), "wb").write(b"\xff\xd8\xff" + rnd(5000))
open(W("empty.apk"), "wb").close()
d = open(W("old.apk"), "rb").read(); open(W("cut.apk"), "wb").write(d[:len(d) // 2])
