#!/usr/bin/env python3
"""Make libv2ray.aar coexist with the Psiphon tunnel AAR.

Both are gomobile builds: they ship duplicate go.* Java classes and a
native library with the same name (libgojni.so). AGP fails packaging
with duplicate classes / duplicate native libraries.

Fix applied to the freshly built libv2ray.aar:
  * drop go/* from classes.jar (Psiphon provides go.Seq etc.)
  * rename jni/<abi>/libgojni.so -> libgojn2.so, patch its SONAME
    string (same length) and patch loadLibrary("gojni") -> "gojn2"
    in the remaining .class files (same length, constant pool safe).
"""
import io
import os
import sys
import zipfile

path = sys.argv[1]
zin = zipfile.ZipFile(path)
tmp = path + ".tmp"
zout = zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    name = item.filename
    data = zin.read(name)
    if name.endswith("/libgojni.so"):
        name = name[: -len("libgojni.so")] + "libgojn2.so"
        data = data.replace(b"libgojni.so", b"libgojn2.so")
        print("renamed native lib:", name)
    if name == "classes.jar":
        cj = zipfile.ZipFile(io.BytesIO(data))
        buf = io.BytesIO()
        co = zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED)
        for ci in cj.infolist():
            if ci.filename.startswith("go/"):
                continue
            cd = cj.read(ci.filename)
            if ci.filename.endswith(".class"):
                cd = cd.replace(b"gojni", b"gojn2")
            co.writestr(ci, cd)
        co.close()
        data = buf.getvalue()
    zout.writestr(name, data)
zout.close()
zin.close()
os.replace(tmp, path)
print("fixed", path)
for n in zipfile.ZipFile(path).namelist():
    print(" ", n)
