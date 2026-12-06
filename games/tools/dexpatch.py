"""Tiny helper for the per-game dex patches: check the input file's SHA-256, patch bytes in classes.dex with
sanity checks, fix the dex checksums and write an unsigned APK (sign it afterwards with sign.sh).

Usage: dexpatch.py <game> in.apk out.apk     where <game> is flappybird or angrybirds
"""
import hashlib, struct, sys, zipfile, zlib

PATCHES = {
    # Flappy Bird 1.3 (AndEngine). Six setRequestedOrientation calls (invoke-virtual, 3 code units each) become nops so the
    # game stops forcing portrait, and one comparison in the "crop" scaling code is flipped (if-gez -> if-ltz) so the whole
    # game fits inside the screen (letterbox) instead of cropping the top and bottom.
    "flappybird": dict(
        sha256="a3e6958ce2100966f4e207778e4cdbe72788214148c7f4bfd042ba365498deb3",
        edits=[(o, bytes.fromhex("6e203127"), 6, b"\0" * 6) for o in (0x04b446, 0x04b458, 0x04b4dc, 0x04b4e4, 0x04b4f6, 0x04b57a)]
        + [(0x0fab9a, bytes.fromhex("3b01"), 2, bytes.fromhex("3a01"))],
    ),
    # Angry Birds 4.2.0. With targetSdk >= 26 Android rejects the game's Google Play billing bindService call (there is no
    # Play Store here) and the game crashes on start. The call is replaced by nops and the result register set to 0 (false).
    "angrybirds": dict(
        sha256="84c1aef882c7439307bc452a647c5f2c898b5b34ac376042961741c619d08632",
        edits=[(0x32474e, bytes.fromhex("6e400c001023"), 6, b"\0" * 6), (0x324754, bytes.fromhex("0a00"), 2, bytes.fromhex("1200"))],
    ),
}

game, src, dst = sys.argv[1:4]
p = PATCHES[game]
if hashlib.sha256(open(src, "rb").read()).hexdigest() != p["sha256"]:
    sys.exit("input APK is not the version this patch was made for (SHA-256 differs); see games/README.md")
z = zipfile.ZipFile(src)
d = bytearray(z.read("classes.dex"))
for off, expect, n, new in p["edits"]:
    assert bytes(d[off:off + len(expect)]) == expect, "unexpected bytes at 0x%x" % off
    d[off:off + n] = new
d[12:32] = hashlib.sha1(bytes(d[32:])).digest()
struct.pack_into("<I", d, 8, zlib.adler32(bytes(d[12:])) & 0xffffffff)
out = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
for it in z.infolist():
    if it.filename.startswith("META-INF/"):
        continue
    out.writestr(it, bytes(d) if it.filename == "classes.dex" else z.read(it.filename))
out.close()
print("ok", game)
