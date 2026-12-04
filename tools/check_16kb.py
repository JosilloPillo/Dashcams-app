"""Comprueba que las librerías nativas (.so) de un APK/AAB están alineadas a 16 KB.

Uso: python3 tools/check_16kb.py app.apk [app.aab ...]
Lee las cabeceras ELF (PT_LOAD) de cada .so de 64 bits: p_align tiene que ser >= 16384.
"""
import struct
import sys
import zipfile

PT_LOAD = 1
ok = True
for path in sys.argv[1:]:
    with zipfile.ZipFile(path) as z:
        for name in sorted(z.namelist()):
            if not name.endswith(".so") or not ("arm64-v8a" in name or "x86_64" in name):
                continue
            data = z.read(name)
            if data[:4] != b"\x7fELF" or data[4] != 2:
                continue
            phoff = struct.unpack_from("<Q", data, 0x20)[0]
            phentsize, phnum = struct.unpack_from("<HH", data, 0x36)
            aligns = []
            for i in range(phnum):
                off = phoff + i * phentsize
                p_type = struct.unpack_from("<I", data, off)[0]
                if p_type == PT_LOAD:
                    aligns.append(struct.unpack_from("<Q", data, off + 0x30)[0])
            good = all(a >= 16384 for a in aligns)
            ok &= good
            print(f"{'OK ' if good else 'MAL'} {min(aligns) // 1024:>3} KB  {path.split('/')[-1]}: {name}")
print("Todas alineadas a 16 KB" if ok else "HAY LIBRERÍAS SIN ALINEAR A 16 KB")
