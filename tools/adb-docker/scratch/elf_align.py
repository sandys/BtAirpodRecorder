#!/usr/bin/env python3
"""Report the max LOAD segment alignment of every .so in an APK (16 KB = 0x4000 required).

Also reports whether the zip entry is stored uncompressed at a 16 KB-aligned offset.
Usage: elf_align.py <app.apk>
"""
import struct
import sys
import zipfile

apk = sys.argv[1]
bad = 0
with zipfile.ZipFile(apk) as z:
    for info in z.infolist():
        if not (info.filename.startswith("lib/") and info.filename.endswith(".so")):
            continue
        data = z.read(info)
        if data[:4] != b"\x7fELF" or data[4] != 2:
            print(f"?? {info.filename}: not ELF64")
            continue
        endian = "<" if data[5] == 1 else ">"
        phoff = struct.unpack_from(endian + "Q", data, 0x20)[0]
        phentsize, phnum = struct.unpack_from(endian + "HH", data, 0x36)
        aligns = []
        for i in range(phnum):
            off = phoff + i * phentsize
            p_type = struct.unpack_from(endian + "I", data, off)[0]
            if p_type == 1:  # PT_LOAD
                aligns.append(struct.unpack_from(endian + "Q", data, off + 0x30)[0])
        a = min(aligns) if aligns else 0
        ok = a >= 0x4000
        stored = info.compress_type == zipfile.ZIP_STORED
        # data offset = local header offset + 30 + name length + extra length (read from the local header)
        with open(apk, "rb") as fh:
            fh.seek(info.header_offset)
            hdr = fh.read(30)
        name_len, extra_len = struct.unpack_from("<HH", hdr, 26)
        data_off = info.header_offset + 30 + name_len + extra_len
        zip_ok = (not stored) or data_off % 0x4000 == 0
        bad += 0 if (ok and zip_ok) else 1
        print(f"{'OK ' if ok and zip_ok else 'BAD'} align=0x{a:x} {'stored' if stored else 'deflated'} "
              f"zipoff%16K={data_off % 0x4000:5d} {len(data) / 1e6:6.2f} MB  {info.filename}")
print(f"\n{bad} library(ies) not 16 KB-ready (ELF LOAD alignment or zip offset)")
