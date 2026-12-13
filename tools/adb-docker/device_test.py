#!/usr/bin/env python3
"""Re-runnable on-device test run for the app (WSL2 + adb in Docker + usbipd-win).

One command, safe to repeat while developing:
  1. attach the phone to WSL and make sure adb-in-Docker sees it (authorised);
  2. resolve the APK: --apk <file>, --run-id <GitHub run>, or (default) the latest
     successful `Build and validate` run on main; downloads are cached by commit;
  3. install it (skipped if that exact APK is already installed; --force-install);
  4. preflight: wake the screen and wait for you to unlock it;
  5. S0 smoke: launch the app cold, prove it is alive, did not crash, and that the
     embedded JS rendered the main screen (no Metro needed);
  6. run the acceptance scenarios (tools/adb-docker/acceptance, S1..S9; physical
     steps are prompted);
  7. write a run summary and append it to logs/device-test-history.jsonl, then print
     regressions vs the previous run. Exit code 1 if anything FAILED.

Examples:
  tools/adb-docker/device-test.sh                       # latest CI APK, all scenarios
  tools/adb-docker/device-test.sh --scenarios S1,S2     # quick BT recording check
  tools/adb-docker/device-test.sh --smoke-only          # install + launch check only
  tools/adb-docker/device-test.sh --apk path/app-debug.apk -- --engine AUDIO_RECORD
Arguments after `--` are passed to acceptance/run_acceptance.py live.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
LOGS = os.path.join(HERE, "logs")
CACHE = os.path.join(LOGS, "apk-cache")
STATE_FILE = os.path.join(LOGS, "device-state.json")
HISTORY = os.path.join(LOGS, "device-test-history.jsonl")
REPO = "sandys/BtAirpodRecorder"
API = f"https://api.github.com/repos/{REPO}"
PKG = "com.robustbluetoothheadsetvoicenotes"
ACTIVITY = f"{PKG}/.MainActivity"
UI_MARKERS = ("audio input:",)  # the pinned, always-visible device selector card (App.tsx)
ALL_SCENARIOS = "S1,S2,S3,S4,S5,S6,S7,S8,S9"


def log(msg):
    print(f"[device-test] {msg}", flush=True)


def die(msg, code=2):
    print(f"[device-test] ERROR: {msg}", file=sys.stderr, flush=True)
    sys.exit(code)


class Phone:
    def __init__(self, serial, container):
        self.serial, self.container = serial, container

    def adb(self, *args, timeout=60):
        r = subprocess.run(["docker", "exec", self.container, "adb", "-s", self.serial, *args],
                           capture_output=True, text=True, timeout=timeout)
        return r.returncode, (r.stdout + r.stderr)

    def sh(self, *args, timeout=60):
        return self.adb("shell", *args, timeout=timeout)[1]

    def state(self):
        r = subprocess.run(["docker", "exec", self.container, "adb", "devices"],
                           capture_output=True, text=True, timeout=30)
        m = re.search(rf"^{re.escape(self.serial)}\s+(\S+)", r.stdout, re.M)
        return m.group(1) if m else None


# ----------------------------------------------------------------------------- 1. attach
def container_running(name):
    r = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", name], capture_output=True, text=True)
    return r.returncode == 0 and r.stdout.strip() == "true", r.returncode == 0


def ensure_phone(a):
    phone = Phone(a.serial, a.container)
    running, exists = container_running(a.container)
    if not exists:
        log("adb container missing; running setup.sh (builds the image, verifies logcat)")
        if subprocess.run([os.path.join(HERE, "setup.sh"), "--yes"]).returncode != 0:
            die("setup.sh failed")
    elif not running:
        subprocess.run(["docker", "start", a.container], capture_output=True)
    if phone.state() != "device":
        r = subprocess.run([sys.executable, os.path.join(HERE, "usbipd.py"), "--yes"])
        if r.returncode != 0:
            die("could not attach the phone to WSL (see usbipd.py output)")
    deadline = time.time() + 120
    warned = False
    while time.time() < deadline:
        st = phone.state()
        if st == "device":
            log(f"phone {a.serial} connected and authorised")
            return phone
        if st == "unauthorized" and not warned:
            log("phone is UNAUTHORIZED: unlock it and tap Allow on 'Allow USB debugging?'")
            warned = True
        time.sleep(3)
    die(f"phone {a.serial} not ready (state={phone.state()})")


# ----------------------------------------------------------------------------- 2. APK
def gh(path):
    req = urllib.request.Request(f"{API}/{path}", headers={"User-Agent": "device-test",
                                                           "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def git(*args):
    r = subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True)
    return r.stdout.strip() if r.returncode == 0 else ""


def latest_run(a):
    if a.run_id:
        r = gh(f"actions/runs/{a.run_id}")
        if r.get("conclusion") != "success":
            die(f"run {a.run_id} is {r.get('status')}/{r.get('conclusion')}, not a successful build")
        return r
    head = git("rev-parse", "HEAD")
    runs = gh("actions/workflows/validate.yml/runs?branch=main&per_page=10")["workflow_runs"]
    for_head = [r for r in runs if r["head_sha"] == head]
    if a.wait_ci and not for_head:
        log(f"waiting for CI to register a run for HEAD {head[:7]} (pushed?)...")
        for _ in range(18):  # up to ~3 min
            time.sleep(10)
            runs = gh("actions/workflows/validate.yml/runs?branch=main&per_page=10")["workflow_runs"]
            for_head = [r for r in runs if r["head_sha"] == head]
            if for_head:
                break
        if not for_head:
            die(f"no CI run for HEAD {head[:7]}: push it first, or note that docs-only changes do not trigger CI")
    if a.wait_ci and for_head[0]["status"] != "completed":
        log(f"waiting for CI run #{for_head[0]['run_number']} on HEAD {head[:7]}...")
        while True:
            time.sleep(20)
            r = gh(f"actions/runs/{for_head[0]['id']}")
            if r["status"] == "completed":
                break
        if r.get("conclusion") != "success":
            die(f"CI run #{r['run_number']} for HEAD {head[:7]} concluded {r.get('conclusion')}; fix the build first")
    runs = gh("actions/workflows/validate.yml/runs?branch=main&status=success&per_page=1")["workflow_runs"]
    if not runs:
        die("no successful CI run on main yet")
    run = runs[0]
    if head and run["head_sha"] != head:
        behind = git("rev-list", "--count", f"{run['head_sha']}..HEAD") or "?"
        log(f"WARNING: newest green CI build is {run['head_sha'][:7]}; local HEAD {head[:7]} is {behind} "
            "commit(s) ahead (push and use --wait-ci, or pass --apk for a local build)")
    return run


def resolve_apk(a):
    if a.apk:
        if not os.path.isfile(a.apk):
            die(f"--apk {a.apk} not found")
        return os.path.abspath(a.apk), {"source": "local", "path": os.path.abspath(a.apk)}
    run = latest_run(a)
    sha = run["head_sha"]
    path = os.path.join(CACHE, f"{sha}.apk")
    meta = {"source": "ci", "run_id": run["id"], "run_number": run["run_number"], "sha": sha}
    if not os.path.isfile(path):
        os.makedirs(CACHE, exist_ok=True)
        url = f"https://nightly.link/{REPO}/actions/runs/{run['id']}/app-debug-apk.zip"
        log(f"downloading APK of CI run #{run['run_number']} ({sha[:7]})")
        zpath = path + ".zip"
        urllib.request.urlretrieve(url, zpath)
        try:
            with zipfile.ZipFile(zpath) as z:
                with z.open("app-debug.apk") as src, open(path, "wb") as dst:
                    dst.write(src.read())
        except (zipfile.BadZipFile, KeyError) as e:
            die(f"artifact download for run {run['id']} is not a valid APK zip ({e}); artifacts expire after 14 days")
        finally:
            os.remove(zpath)
    else:
        log(f"using cached APK for {sha[:7]} (CI run #{run['run_number']})")
    return path, meta


def check_apk(path):
    with zipfile.ZipFile(path) as z:
        names = set(z.namelist())
    if "assets/index.android.bundle" not in names:
        die(f"{path} has no embedded JS bundle; it would need a Metro server")
    abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2})
    with open(path, "rb") as fh:
        digest = hashlib.sha256(fh.read()).hexdigest()
    return digest, abis


# ----------------------------------------------------------------------------- 3. install
def load_state():
    try:
        with open(STATE_FILE) as fh:
            return json.load(fh)
    except (OSError, ValueError):
        return {}


def save_state(st):
    os.makedirs(LOGS, exist_ok=True)
    with open(STATE_FILE, "w") as fh:
        json.dump(st, fh, indent=2)


def installed(phone):
    return f"package:{PKG}" in phone.sh("pm", "list", "packages", PKG, timeout=30)


CHUNK = 512 * 1024


def chunked_transfer(a, phone, apk, remote):
    """Write `apk` to `remote` on the phone in CHUNK pieces (dd at offset); retry stalled chunks. Returns retries."""
    data = open(apk, "rb").read()
    phone.sh("rm", "-f", remote, timeout=30)
    retries = 0
    for off in range(0, len(data), CHUNK):
        piece = data[off:off + CHUNK]
        cmd = f"dd of={remote} bs={CHUNK} seek={off // CHUNK} conv=notrunc 2>/dev/null"
        for attempt in range(6):
            try:
                subprocess.run(["docker", "exec", "-i", a.container, "adb", "-s", a.serial, "exec-in", cmd],
                               input=piece, capture_output=True, timeout=15)
                size = phone.sh("stat", "-c", "%s", remote, timeout=30).strip()
                if size.isdigit() and int(size) >= off + len(piece):
                    break
            except subprocess.TimeoutExpired:
                pass
            retries += 1
        else:
            die(f"chunk at offset {off} stalled 6 times (USB link unhealthy; replug the cable)")
    return retries


def install(a, phone, apk, digest):
    st = load_state()
    if not a.force_install and st.get("installed_apk_sha256") == digest and installed(phone):
        log("this exact APK is already installed; skipping install (--force-install to reinstall)")
        return
    remote = "/data/local/tmp/device-test.apk"
    size_mb = os.path.getsize(apk) / 1e6
    remote_sum = phone.sh("sha256sum", remote, timeout=60).split()[:1]
    if remote_sum == [digest]:
        log("APK already on the phone (same sha256); skipping transfer")
    else:
        subprocess.run(["docker", "cp", apk, f"{a.container}:/tmp/app-debug.apk"], check=True, capture_output=True)
        # Large PC->phone transfers stall unpredictably over usbip (adb push and one long exec-in both hung
        # for minutes). Small writes succeed, so send 512 KB chunks with dd at their offsets and retry any
        # chunk that stalls (measured: 41 MB in 17 s with 2 retried chunks).
        log(f"transferring {size_mb:.1f} MB in 512 KB chunks...")
        t0 = time.time()
        retries = chunked_transfer(a, phone, apk, remote)
        got = phone.sh("sha256sum", remote, timeout=60).split()[:1]
        if got != [digest]:
            die(f"transfer corrupted or incomplete (phone sha256 {got}, expected {digest[:16]})")
        log(f"transferred and verified in {time.time() - t0:.0f}s ({retries} chunk retries)")
    out = phone.sh("pm", "install", "-r", "-t", remote, timeout=300)
    if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out:
        if not a.allow_uninstall:
            die("the installed app is signed with a different key (e.g. a local build or a regenerated CI key). "
                "Rerun with --allow-uninstall (deletes the app's local recordings on the phone).")
        log("signature changed: uninstalling the old build (its app-private recordings are deleted)")
        phone.adb("uninstall", PKG, timeout=120)
        out = phone.sh("pm", "install", "-t", remote, timeout=300)
    if "Success" not in out:
        die(f"install failed: {out.strip()[-400:]} (if the phone shows a prompt, e.g. Auto Blocker, allow it)")
    st["installed_apk_sha256"] = digest
    st["installed_at"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    save_state(st)
    log("installed")


# ----------------------------------------------------------------------------- 4. preflight
def unlocked(phone):
    awake = "mWakefulness=Awake" in phone.sh("dumpsys", "power", timeout=30)
    keyguard = "isKeyguardShowing=true" in phone.sh("dumpsys", "window", timeout=30)
    return awake and not keyguard


STAY_ON_KEY = "stay_on_while_plugged_in"


def keep_screen_on(phone):
    """Keep the screen on while plugged in for the run (prevents the charging screensaver); returns the old value."""
    old = phone.sh("settings", "get", "global", STAY_ON_KEY, timeout=15).strip()
    phone.sh("settings", "put", "global", STAY_ON_KEY, "7", timeout=15)  # AC|USB|wireless
    return old if re.fullmatch(r"\d+", old) else "0"


def restore_screen(phone, old):
    phone.sh("settings", "put", "global", STAY_ON_KEY, old, timeout=15)


def preflight(a, phone):
    for perm in ("RECORD_AUDIO", "BLUETOOTH_CONNECT", "POST_NOTIFICATIONS"):
        phone.sh("pm", "grant", PKG, f"android.permission.{perm}", timeout=15)
    phone.sh("input", "keyevent", "KEYCODE_WAKEUP", timeout=15)
    phone.sh("wm", "dismiss-keyguard", timeout=15)
    phone.sh("cmd", "statusbar", "collapse", timeout=15)  # a pulled-down shade would cover the app
    if unlocked(phone):
        return
    deadline = time.time() + a.unlock_timeout
    next_msg = 0.0
    while time.time() < deadline:
        if time.time() >= next_msg:
            left = int(deadline - time.time())
            log(f">>> UNLOCK THE PHONE now (waiting up to {left}s; screen stays on during the run) <<<")
            next_msg = time.time() + 30
        time.sleep(2)
        phone.sh("input", "keyevent", "KEYCODE_WAKEUP", timeout=15)
        if unlocked(phone):
            log("phone unlocked")
            return
    die("phone still locked or screen off")


# ----------------------------------------------------------------------------- 5. S0 smoke
def tap_text(phone, ui, labels):
    """Tap the first UI node whose text is one of `labels` (uiautomator dump XML). Returns the label or None."""
    for label in labels:
        m = re.search(r'text="' + re.escape(label) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            phone.sh("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2), timeout=15)
            return label
    return None


def tap_desc(phone, ui, desc):
    """Tap the UI node whose accessibility label (content-desc) is exactly `desc`."""
    m = re.search(r'content-desc="' + re.escape(desc) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui)
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    phone.sh("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2), timeout=15)
    return True


def dump_ui(phone):
    phone.sh("uiautomator", "dump", "/sdcard/device-test-ui.xml", timeout=60)
    return phone.sh("cat", "/sdcard/device-test-ui.xml", timeout=30)


def check_record_controls(phone, ui):
    """Record/Pause/Finish must be on screen without scrolling, Record in the upper part of the screen."""
    size = re.search(r"(\d+)x(\d+)", phone.sh("wm", "size", timeout=15))
    height = int(size.group(2)) if size else 2340
    found = {}
    for label in ("Start recording", "Pause recording", "Resume recording", "Finish recording"):
        m = re.search(r'content-desc="' + re.escape(label) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui)
        if m:
            found[label] = int(m.group(2))
    have_pause = "Pause recording" in found or "Resume recording" in found
    start_y = found.get("Start recording")
    ok = start_y is not None and have_pause and "Finish recording" in found and start_y < 0.6 * height
    return ("record_controls_visible", "PASS" if ok else "FAIL",
            f"on screen: {sorted(found)}; 'Start recording' top y={start_y} (limit {int(0.6 * height)}px)")


def check_status_bar(phone, ui):
    """App in front: the status bar must be visible and no labelled app element may sit under it."""
    win = phone.sh("dumpsys", "window", timeout=60)
    m = re.search(r"type=statusBars frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\] visible=(\w+)", win)
    if not m:
        return ("status_bar_visible", "FAIL", "status bar inset not found in dumpsys window")
    bar_bottom, visible = int(m.group(4)), m.group(5) == "true"
    tops = []
    for node in re.findall(r"<node [^>]*>", ui):
        if f'package="{PKG}"' not in node:
            continue
        label = re.search(r'(?:text|content-desc)="([^"]+)"', node)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if label and b:
            tops.append((int(b.group(2)), label.group(1)[:40]))
    if not tops:
        return ("status_bar_visible", "FAIL", "no labelled app elements in the UI dump")
    top_y, top_label = min(tops)
    ok = visible and top_y >= bar_bottom
    return ("status_bar_visible", "PASS" if ok else "FAIL",
            f"status bar visible={visible} height={bar_bottom}px; topmost app element '{top_label}' at y={top_y}px")


def check_event_log_screen(phone):
    """Open the Event log screen from the main screen, verify its controls render, close it."""
    ui = dump_ui(phone)
    if not tap_text(phone, ui, ("Event log",)):
        return ("event_log_screen", "FAIL", "no 'Event log' button on the main screen")
    for _ in range(6):
        time.sleep(1.0)
        ui = dump_ui(phone)
        if 'content-desc="Close event log"' in ui:
            break
    found = [d for d in ("Close event log", "Share event log as JSON", "Clear event log")
             if f'content-desc="{d}"' in ui]
    rows = len(re.findall(r'content-desc="[^"]*\d\d:\d\d:\d\d', ui))
    closed = tap_desc(phone, ui, "Close event log")
    ok = len(found) == 3 and closed
    return ("event_log_screen", "PASS" if ok else "FAIL",
            f"opened; controls {found}; ~{rows} timestamped rows visible; closed={closed}")


def elf_16kb(apk):
    """(misaligned_libs, total) from the APK: LOAD segment alignment below 16 KB."""
    import struct
    bad, total = [], 0
    with zipfile.ZipFile(apk) as z:
        for info in z.infolist():
            if not (info.filename.startswith("lib/") and info.filename.endswith(".so")):
                continue
            data = z.read(info)
            if data[:4] != b"\x7fELF" or data[4] != 2:
                continue
            total += 1
            e = "<" if data[5] == 1 else ">"
            phoff = struct.unpack_from(e + "Q", data, 0x20)[0]
            phentsize, phnum = struct.unpack_from(e + "HH", data, 0x36)
            aligns = [struct.unpack_from(e + "Q", data, phoff + i * phentsize + 0x30)[0]
                      for i in range(phnum)
                      if struct.unpack_from(e + "I", data, phoff + i * phentsize)[0] == 1]
            if aligns and min(aligns) < 0x4000:
                bad.append(info.filename.split("/")[-1])
    return bad, total


def s0_smoke(phone, out_dir, apk):
    checks = []
    bad, total = elf_16kb(apk)
    checks.append(("elf_16kb_alignment", "FAIL" if bad else "PASS",
                   f"{len(bad)}/{total} native libs below 16 KB LOAD alignment: {', '.join(bad)}" if bad
                   else f"all {total} native libs 16 KB-aligned"))
    phone.sh("am", "force-stop", PKG, timeout=30)
    phone.adb("logcat", "-b", "all", "-c", timeout=30)
    t0 = time.time()
    launch = phone.sh("am", "start", "-W", "-n", ACTIVITY, timeout=60)
    total_ms = re.search(r"TotalTime: (\d+)", launch)
    checks.append(("launched", "PASS" if "Status: ok" in launch else "FAIL",
                   f"am start: {('TotalTime ' + total_ms.group(1) + ' ms') if total_ms else launch.strip()[-200:]}"))
    ui = ""
    dismissed = None
    for _ in range(12):  # the JS bundle needs a moment to render
        time.sleep(1.5)
        phone.sh("uiautomator", "dump", "/sdcard/device-test-ui.xml", timeout=60)
        ui = phone.sh("cat", "/sdcard/device-test-ui.xml", timeout=30)
        if f'package="{PKG}"' not in ui and 'package="com.android.systemui"' in ui:
            # Notification shade / quick settings is covering the app (operator pulled it down).
            phone.sh("cmd", "statusbar", "collapse", timeout=15)
            continue
        if "16 KB-compatible" in ui or "Android app compatibility" in ui:
            # Debuggable-app compatibility dialog (see elf_16kb_alignment). Suppress it for this
            # package so it cannot cover the app during the scenarios.
            dismissed = tap_text(phone, ui, ("Don't show again", "OK")) or dismissed
            continue
        if all(m in ui.lower() for m in UI_MARKERS):
            break
    if dismissed:
        checks.append(("compat_dialog", "WARN", f"Android 16 KB compatibility dialog shown; tapped '{dismissed}'"))
    rendered = all(m in ui.lower() for m in UI_MARKERS)
    checks.append(("js_rendered", "PASS" if rendered else "FAIL",
                   f"main screen markers {UI_MARKERS} {'found' if rendered else 'NOT found'} in the UI dump "
                   f"after {time.time() - t0:.1f}s"))
    if rendered:
        checks.append(check_status_bar(phone, ui))
        checks.append(check_record_controls(phone, ui))
        checks.append(check_event_log_screen(phone))
    pid = phone.sh("pidof", PKG, timeout=15).strip()
    checks.append(("process_alive", "PASS" if pid else "FAIL", f"pid {pid or 'none'}"))
    logs = phone.adb("logcat", "-b", "all", "-d", "-v", "threadtime", timeout=120)[1]
    crash = [l for l in logs.splitlines() if f"Process: {PKG}," in l]  # AndroidRuntime line after FATAL EXCEPTION
    js_err = [l for l in logs.splitlines() if "Unable to load script" in l or
              ("ReactNativeJS" in l and " E " in l)]
    checks.append(("no_crash", "PASS" if not crash else "FAIL", "; ".join(crash[:3]) or "no FATAL EXCEPTION"))
    checks.append(("no_js_errors", "PASS" if not js_err else "FAIL", "; ".join(js_err[:3]) or "none"))
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "S0-logcat.txt"), "w") as fh:
        fh.write(mask(logs))
    with open(os.path.join(out_dir, "S0-ui.xml"), "w") as fh:
        fh.write(mask(ui))
    status = ("FAIL" if any(c[1] == "FAIL" for c in checks)
              else "WARN" if any(c[1] == "WARN" for c in checks) else "PASS")
    return {"scenario": "S0", "title": "Cold launch, standalone JS", "status": status,
            "checks": [{"name": n, "status": s, "detail": d} for n, s, d in checks]}


def mask(text):
    return re.sub(r"\b([0-9A-Fa-f]{2}:){5}([0-9A-Fa-f]{2})\b", lambda m: "XX:XX:XX:XX:" + m.group(0)[-5:], text)


# ----------------------------------------------------------------------------- 6/7. run + history
def run_scenarios(a, out_dir):
    cmd = [sys.executable, os.path.join(HERE, "acceptance", "run_acceptance.py"), "live",
           "--scenarios", a.scenarios, "--serial", a.serial, "--container", a.container,
           "--out", out_dir, *a.passthrough]
    log("running: " + " ".join(cmd[1:]))
    rc = subprocess.run(cmd, cwd=ROOT, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1")).returncode
    results = []
    for name in sorted(os.listdir(out_dir)) if os.path.isdir(out_dir) else []:
        if re.match(r"S\d.*\.json$", name):
            with open(os.path.join(out_dir, name)) as fh:
                try:
                    results.append(json.load(fh))
                except ValueError:
                    pass
    return rc, results


def summarise(a, out_dir, meta, digest, results):
    statuses = {r["scenario"]: r["status"] for r in results}
    entry = {"ts": time.strftime("%Y-%m-%dT%H:%M:%S"), "apk": meta, "apk_sha256": digest[:16],
             "local_head": git("rev-parse", "--short", "HEAD"), "scenarios": statuses, "out": out_dir}
    prev = None
    if os.path.isfile(HISTORY):
        with open(HISTORY) as fh:
            lines = [l for l in fh if l.strip()]
        prev = json.loads(lines[-1]) if lines else None
    with open(HISTORY, "a") as fh:
        fh.write(json.dumps(entry) + "\n")
    with open(os.path.join(out_dir, "device-test-summary.json"), "w") as fh:
        json.dump(entry, fh, indent=2)
    print("\n================ device test summary ================")
    print(f"APK: {meta.get('source')} {meta.get('sha', meta.get('path', ''))[:12]} "
          f"(CI run #{meta.get('run_number', '-')}); local HEAD {entry['local_head']}")
    for r in results:
        print(f"  {r['scenario']:<4} {r['status']:<13} {r.get('title', '')}")
        for c in r.get("checks", []):
            if c.get("status") in ("FAIL", "INCONCLUSIVE", "WARN"):
                print(f"         - {c['status']}: {c['name']}: {str(c.get('detail', ''))[:160]}")
    if prev:
        reg = [s for s, st in statuses.items() if st == "FAIL" and prev.get("scenarios", {}).get(s) == "PASS"]
        fixed = [s for s, st in statuses.items() if st == "PASS" and prev.get("scenarios", {}).get(s) == "FAIL"]
        print(f"vs previous run ({prev['ts']}, APK {str(prev.get('apk', {}).get('sha', '-'))[:7]}): "
              f"regressions {reg or 'none'}; fixed {fixed or 'none'}")
    print(f"results: {out_dir}\nhistory: {HISTORY}")


def main():
    argv = sys.argv[1:]
    passthrough = []
    if "--" in argv:
        i = argv.index("--")
        argv, passthrough = argv[:i], argv[i + 1:]
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    src = p.add_mutually_exclusive_group()
    src.add_argument("--apk", help="install this APK instead of downloading from CI")
    src.add_argument("--run-id", type=int, help="use the APK of this GitHub Actions run")
    p.add_argument("--wait-ci", action="store_true", help="if CI for local HEAD is running, wait for it")
    p.add_argument("--scenarios", default=ALL_SCENARIOS, help=f"default {ALL_SCENARIOS}")
    p.add_argument("--smoke-only", action="store_true", help="install + S0 launch check only")
    p.add_argument("--skip-install", action="store_true")
    p.add_argument("--force-install", action="store_true")
    p.add_argument("--allow-uninstall", action="store_true",
                   help="if the signing key changed, uninstall first (deletes the app's recordings)")
    p.add_argument("--unlock-timeout", type=int, default=300)
    p.add_argument("--serial", default="RZCY30KJ5HR")
    p.add_argument("--container", default="adb-usb")
    a = p.parse_args(argv)
    a.passthrough = passthrough

    phone = ensure_phone(a)
    apk, meta = resolve_apk(a)
    digest, abis = check_apk(apk)
    log(f"APK {os.path.basename(apk)} sha256 {digest[:16]} ABIs {abis}")
    if not a.skip_install:
        install(a, phone, apk, digest)
    elif not installed(phone):
        die("--skip-install but the app is not installed")
    old_stay_on = keep_screen_on(phone)
    try:
        run_on_phone(a, phone, meta, digest, apk)
    finally:
        restore_screen(phone, old_stay_on)
        log(f"restored {STAY_ON_KEY}={old_stay_on}")


def run_on_phone(a, phone, meta, digest, apk):
    preflight(a, phone)
    out_dir = os.path.join(LOGS, f"device-test-{time.strftime('%Y%m%d-%H%M%S')}")
    s0 = s0_smoke(phone, out_dir, apk)
    with open(os.path.join(out_dir, "S0.json"), "w") as fh:
        json.dump(s0, fh, indent=2)
    log(f"S0 {s0['status']}: " + "; ".join(f"{c['name']}={c['status']}" for c in s0["checks"]))
    results = [s0]
    rc = 0
    if not a.smoke_only and s0["status"] != "FAIL":
        rc, more = run_scenarios(a, out_dir)
        results += [r for r in more if r["scenario"] != "S0"]
    elif not a.smoke_only:
        log("S0 failed: skipping the scenarios (the app does not start)")
    summarise(a, out_dir, meta, digest, results)
    if rc != 0 and len(results) <= 1 and not a.smoke_only:
        log(f"scenario runner aborted (exit {rc}) before producing results: see its message above")
    failed = any(r["status"] == "FAIL" for r in results) or rc != 0
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
