import zipfile, os, struct
root = r"C:\Users\Qiran\Documents\deepseek-harness\default-workspace\lumix"
src = os.path.join(root, "ext30-raw.apk")
dst = os.path.join(root, "ext30-final.apk")
dex3 = open(os.path.join(root, "inject-build", "dex", "classes.dex"), "rb").read()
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
        if name.endswith(".so") or name == "resources.arsc":
            zi.compress_type = zipfile.ZIP_STORED
            pos = zout.fp.tell()
            pad = (ALIGN - ((pos + 30 + len(name.encode())) % ALIGN)) % ALIGN
            if pad:
                if pad < 4: pad += ALIGN
                body = pad - 4
                zi.extra = struct.pack("<HH", 0xD935, body) + b"\x00" * body
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, data)
    zi = zipfile.ZipInfo("classes3.dex")
    zi.compress_type = zipfile.ZIP_DEFLATED
    zout.writestr(zi, dex3)
zin.close()
z = zipfile.ZipFile(dst)
d = z.read("classes3.dex")
for k in (b"HelpView", b"FsrView", b"UsbView", b"UvcView", b"S5ServiceMode"):
    print(k.decode(), "->", k in d)
so = [i for i in z.infolist() if i.filename.endswith(".so")]
bad = sum(1 for i in so if (i.header_offset+30+len(i.filename.encode())+len(i.extra))%4096 or i.compress_type!=0)
print(".so", len(so), "未对齐", bad)
