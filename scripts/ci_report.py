#!/usr/bin/env python3
"""CI evidence helpers. Emits GitHub Actions annotations (::notice / ::error).

Annotations are readable through the public check-runs API, so CI results can be
verified for this open-source repo without a token.

  ci_report.py sdk-snapshot <out.json>          record installed SDK/NDK/CMake packages
  ci_report.py sdk-diff <before.json>           report packages the build downloaded
  ci_report.py gradle-summary <gradle.log>      report executed/from-cache/up-to-date tasks
  ci_report.py apk-check <app.apk>              require signed, standalone APK; report ABIs
  ci_report.py manifest-check <intermediates>   debug hook in debug manifest, not in release
"""
import json
import os
import re
import subprocess
import sys
import zipfile

SDK = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
WATCHED = ("ndk", "cmake", "build-tools", "platforms")


def notice(title, msg):
    print(f"::notice title={title}::{msg}")


def error(title, msg):
    print(f"::error title={title}::{msg}")


def installed():
    out = {}
    for d in WATCHED:
        path = os.path.join(SDK, d)
        out[d] = sorted(os.listdir(path)) if os.path.isdir(path) else []
    return out


def sdk_snapshot(path):
    with open(path, "w") as fh:
        json.dump(installed(), fh)
    print(json.dumps(installed()))


def sdk_diff(path):
    with open(path) as fh:
        before = json.load(fh)
    after = installed()
    added = {d: sorted(set(after[d]) - set(before.get(d, []))) for d in WATCHED}
    added = {d: v for d, v in added.items() if v}
    if added:
        notice("SDK downloads", f"build downloaded SDK packages: {added}")
    else:
        notice("SDK downloads", "none; the build used only preinstalled runner SDK packages")


def gradle_summary(path):
    text = open(path, errors="replace").read()
    m = re.findall(r"(\d+) actionable tasks?: ([^\n]+)", text)
    build = re.findall(r"BUILD (SUCCESSFUL|FAILED) in ([^\n]+)", text)
    if m:
        total, detail = m[-1]
        notice("Gradle tasks", f"{total} actionable tasks: {detail.strip()}")
    if build:
        notice("Gradle build", f"BUILD {build[-1][0]} in {build[-1][1].strip()}")
    tests = re.findall(r"(\d+) tests? completed, (\d+) failed", text)
    if tests:
        notice("Gradle tests", f"failures reported: {tests}")
    report_failures(text)


def report_failures(text):
    """Surface compile/test/lint failures as public annotations (logs need auth; annotations don't)."""
    root = os.environ.get("GITHUB_WORKSPACE", "")
    # Kotlin compiler: "e: file:///abs/path/File.kt:12:5 message"
    for f, line, col, msg in re.findall(r"^e: (?:file://)?(\S+?\.kts?):(\d+):(\d+) (.+)$", text, re.M)[:15]:
        rel = os.path.relpath(f, root) if root and f.startswith(root) else f
        print(f"::error file={rel},line={line},col={col},title=Kotlin compile::{msg.strip()}")
    # Failed JUnit tests: "ClassName > testName FAILED" followed by the exception line
    for cls, name, exc in re.findall(r"^(\S+) > (.+?) FAILED\n\s+(.+)$", text, re.M)[:15]:
        print(f"::error title=Test failed::{cls}.{name}: {exc.strip()}")
    # Gradle's summary block(s)
    for block in re.findall(r"\* What went wrong:\n(.*?)(?:\n\* Try:|\Z)", text, re.S)[:3]:
        lines = [l.strip() for l in block.strip().splitlines() if l.strip()][:12]
        print(f"::error title=Gradle failure::{' | '.join(lines)[:1800]}")
    # Android lint errors: "path:line: Error: message [Id]"
    for f, line, msg in re.findall(r"^(\S+?):(\d+): Error: (.+)$", text, re.M)[:10]:
        print(f"::error file={os.path.relpath(f, root) if root and f.startswith(root) else f},line={line},"
              f"title=Lint::{msg.strip()}")


def misaligned_16kb(apk):
    """Native libs that are not 16 KB page ready: ELF PT_LOAD p_align < 16 KB, or (stored) zip data offset % 16 KB."""
    import struct
    bad, total = [], 0
    with zipfile.ZipFile(apk) as z, open(apk, "rb") as raw:
        for info in z.infolist():
            if not (info.filename.startswith("lib/") and info.filename.endswith(".so")):
                continue
            data = z.read(info)
            if data[:4] != b"\x7fELF":
                continue
            total += 1
            is64 = data[4] == 2
            e = "<" if data[5] == 1 else ">"
            if is64:
                phoff = struct.unpack_from(e + "Q", data, 0x20)[0]
                phentsize, phnum = struct.unpack_from(e + "HH", data, 0x36)
                aligns = [struct.unpack_from(e + "Q", data, phoff + i * phentsize + 0x30)[0]
                          for i in range(phnum) if struct.unpack_from(e + "I", data, phoff + i * phentsize)[0] == 1]
            else:
                phoff = struct.unpack_from(e + "I", data, 0x1C)[0]
                phentsize, phnum = struct.unpack_from(e + "HH", data, 0x2A)
                aligns = [struct.unpack_from(e + "I", data, phoff + i * phentsize + 0x1C)[0]
                          for i in range(phnum) if struct.unpack_from(e + "I", data, phoff + i * phentsize)[0] == 1]
            raw.seek(info.header_offset)
            name_len, extra_len = struct.unpack_from("<HH", raw.read(30), 26)
            data_off = info.header_offset + 30 + name_len + extra_len
            reasons = []
            if aligns and min(aligns) < 0x4000:
                reasons.append(f"LOAD align 0x{min(aligns):x}")
            if info.compress_type == zipfile.ZIP_STORED and data_off % 0x4000:
                reasons.append(f"zip offset {data_off} not 16 KB-aligned")
            if reasons:
                bad.append(f"{info.filename} ({'; '.join(reasons)})")
    return bad, total


def apk_check(apk):
    if not os.path.isfile(apk):
        folder = os.path.dirname(apk)
        listing = os.listdir(folder) if os.path.isdir(folder) else []
        error("Debug APK", f"{apk} missing (outputs: {listing}); an unsigned build is not installable")
        sys.exit(1)
    signer = os.path.join(SDK, "build-tools", "35.0.0", "apksigner")
    res = subprocess.run([signer, "verify", "--print-certs", apk], capture_output=True, text=True)
    if res.returncode != 0:
        error("Debug APK", f"apksigner verify failed: {res.stderr.strip() or res.stdout.strip()}")
        sys.exit(1)
    digest = re.search(r"certificate SHA-256 digest: ([0-9a-f]+)", res.stdout)
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
    abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2})
    bundled = "assets/index.android.bundle" in names
    size_mb = os.path.getsize(apk) / 1e6
    notice("Debug APK", f"signed (cert SHA-256 {digest.group(1) if digest else '?'}); "
                        f"ABIs {abis}; JS bundle embedded: {bundled}; {size_mb:.1f} MB")
    if not bundled:
        error("Debug APK", "JS bundle missing: the APK would need a Metro dev server")
        sys.exit(1)
    bad, total = misaligned_16kb(apk)
    if bad:
        error("16 KB pages", f"{len(bad)}/{total} native libs not 16 KB-ready: {'; '.join(bad)[:1500]}")
        sys.exit(1)
    notice("16 KB pages", f"all {total} native libs have 16 KB ELF LOAD alignment and 16 KB-aligned zip offsets")


def manifest_check(intermediates):
    """Debug merged manifest must contain the acceptance hook; release must not."""
    hook = "debug.AcceptanceActivity"
    found = {}
    for variant in ("debug", "release"):
        paths = [os.path.join(d, f) for d, _, files in os.walk(intermediates) for f in files
                 if f == "AndroidManifest.xml" and f"{os.sep}merged_manifest{os.sep}" in d + os.sep
                 and f"{os.sep}{variant}{os.sep}" in d + os.sep]
        if not paths:
            error("Manifest check", f"no merged {variant} manifest under {intermediates}")
            sys.exit(1)
        found[variant] = any(hook in open(p, errors="replace").read() for p in paths)
    if not found["debug"]:
        error("Manifest check", "acceptance hook missing from the debug manifest (check is not testing anything)")
        sys.exit(1)
    if found["release"]:
        error("Manifest check", "debug acceptance hook is present in the RELEASE manifest")
        sys.exit(1)
    notice("Manifest check", "acceptance hook present in debug, absent from release merged manifest")


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(2)
    cmd, arg = sys.argv[1], sys.argv[2]
    {"sdk-snapshot": sdk_snapshot, "sdk-diff": sdk_diff, "manifest-check": manifest_check,
     "gradle-summary": gradle_summary, "apk-check": apk_check}[cmd](arg)


if __name__ == "__main__":
    main()
