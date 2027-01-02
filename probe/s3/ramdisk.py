"""ramdisk.py <ramdisk.img> <out.img> <ksuinit> <kernelsu.ko>: does what ksud boot-patch does to a ramdisk."""
import gzip, subprocess, sys
src, out, ksuinit, module = sys.argv[1:]
raw = open(src, "rb").read()
if raw[:2] == b"\x1f\x8b":
    data, kind = gzip.decompress(raw), "gzip"
elif raw[:4] == b"\x02\x21\x4c\x18":
    data, kind = subprocess.run(["lz4", "-dc"], input=raw, stdout=subprocess.PIPE, check=True).stdout, "lz4"
else:
    data, kind = raw, "plain"
pos, init, names = 0, None, 0
while True:
    pos = data.find(b"070701", pos)
    if pos < 0:
        break
    field = [int(data[pos + 6 + 8 * i:pos + 14 + 8 * i], 16) for i in range(13)]
    name = data[pos + 110:pos + 110 + field[11] - 1].decode()
    body = (pos + 110 + field[11] + 3) & ~3
    if name == "init":
        init = data[body:body + field[6]]
        print("init mode %o size %d" % (field[1], field[6]))
    names += 1
    pos = (body + field[6] + 3) & ~3
print(kind, "ramdisk,", names, "entries")
assert init and init[:4] == b"\x7fELF"
def entry(ino, name, body, mode):
    f = [ino, mode, 0, 0, 1, 0, len(body), 0, 0, 0, 0, len(name) + 1, 0]
    e = b"070701" + b"".join(b"%08X" % v for v in f) + name.encode() + b"\0"
    e += b"\0" * (-len(e) % 4) + body
    return e + b"\0" * (-len(e) % 4)
data += b"\0" * (-len(data) % 4)
add = [("init.real", init, 0o100755), ("init", open(ksuinit, "rb").read(), 0o100755),
       ("kernelsu.ko", open(module, "rb").read(), 0o100755), ("ksu_config", b"allow_shell=1", 0o100644)]
for i, (n, b, m) in enumerate(add):
    data += entry(900000 + i, n, b, m)
data += entry(0, "TRAILER!!!", b"", 0)
open(out, "wb").write(gzip.compress(data, 6))
