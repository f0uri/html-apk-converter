import struct, zlib, pathlib
def png(size):
    rows = []
    for y in range(size):
        row = bytearray([0])
        for x in range(size):
            in_box = size*0.18 <= x <= size*0.82 and size*0.18 <= y <= size*0.82
            in_tri = x >= size*0.42 and abs(y-size/2) <= (x-size*0.42)*0.58 and x <= size*0.68
            row += bytes((0,122,255,255) if in_tri else (255,255,255,255) if in_box else (0,122,255,255))
        rows.append(bytes(row))
    raw = b"".join(rows)
    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t+d) & 0xffffffff)
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
root = pathlib.Path(__file__).resolve().parent.parent
for mod in ["app", "template"]:
    for name, size in [("mdpi",48),("hdpi",72),("xhdpi",96),("xxhdpi",144),("xxxhdpi",192)]:
        d = root/mod/"src/main/res"/f"mipmap-{name}"
        d.mkdir(parents=True, exist_ok=True)
        (d/"ic_launcher.png").write_bytes(png(size))
print("icons done")
