import zipfile, os, struct
root = r"C:\Users\Qiran\Documents\deepseek-harness\default-workspace\lumix"
src = os.path.join(root, "ext22-raw.apk")
dst = os.path.join(root, "ext22-final-unaligned.apk")
dex3 = open(os.path.join(root, "inject-build", "dex", "classes.dex"), "rb").read()
print("我们的 dex 大小:", len(dex3))
ALIGN = 4096

zin = zipfile.ZipFile(src)
with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for info in zin.infolist():
        if info.filename == "classes3.dex":
            continue
        data = zin.read(info.filename)
        name = info.filename
        zi = zipfile.ZipInfo(name, date_time=info.date_time)
        zi.external_attr = info.external_attr
        need = name.endswith(".so") or name == "resources.arsc"
        if need:
            zi.compress_type = zipfile.ZIP_STORED
            pos = zout.fp.tell()
            overhead = 30 + len(name.encode())
            pad = (ALIGN - ((pos + overhead) % ALIGN)) % ALIGN
            if pad:
                if pad < 4:
                    pad += ALIGN
                body = pad - 4
                zi.extra = struct.pack("<HH", 0xD935, body) + b"\x00" * body
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, data)
    # 追加我们的 dex
    zi = zipfile.ZipInfo("classes3.dex")
    zi.compress_type = zipfile.ZIP_DEFLATED
    zout.writestr(zi, dex3)
zin.close()

z = zipfile.ZipFile(dst)
print("dex 列表:", [(i.filename, i.file_size) for i in z.infolist() if i.filename.endswith(".dex")])
bad = 0
for i in z.infolist():
    if i.filename.endswith(".so"):
        off = i.header_offset + 30 + len(i.filename.encode()) + len(i.extra)
        if off % ALIGN or i.compress_type != 0:
            bad += 1
print("未对齐 .so:", bad, " 大小", os.path.getsize(dst)//1024//1024, "MB")
