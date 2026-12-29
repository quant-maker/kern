# -*- coding: utf-8 -*-
"""Download + extract Android toolchain into <repo>/.toolchain (Windows)."""
import os, sys, time, shutil, zipfile, urllib.request, concurrent.futures, traceback

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TC = os.path.join(ROOT, ".toolchain")
DL = os.path.join(TC, "dl")
os.makedirs(DL, exist_ok=True)
LOG = os.path.join(ROOT, ".bootstrap", "setup.log")

def log(msg):
    line = "[%s] %s" % (time.strftime("%H:%M:%S"), msg)
    print(line, flush=True)
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(line + "\n")

BASE = "https://dl.google.com/android/repository/"
FILES = {
    "jdk17.zip": "https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip",
    "commandlinetools.zip": BASE + "commandlinetools-win-11076708_latest.zip",
    "platform-tools.zip": BASE + "platform-tools-latest-windows.zip",
    "platform-34.zip": BASE + "platform-34-ext12_r01.zip",
    "build-tools-34.zip": BASE + "build-tools_r34-windows.zip",
    "ndk-r27c.zip": BASE + "android-ndk-r27c-windows.zip",
    "cmake-3.22.1.zip": BASE + "cmake-3.22.1-windows.zip",
    "gradle-8.7.zip": "https://mirrors.cloud.tencent.com/gradle/gradle-8.7-bin.zip",
}

def download(name, url):
    dst = os.path.join(DL, name)
    part = dst + ".part"
    if os.path.exists(dst) and os.path.getsize(dst) > 1024 * 1024:
        log("skip %s (%d MB)" % (name, os.path.getsize(dst) // 1048576))
        return dst
    for attempt in range(1, 4):
        try:
            log("download %s ..." % name)
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=120) as r, open(part, "wb") as f:
                total = int(r.headers.get("Content-Length") or 0)
                got = 0
                while True:
                    chunk = r.read(1024 * 1024)
                    if not chunk:
                        break
                    f.write(chunk)
                    got += len(chunk)
                    if total and got // (20 * 1048576) != (got - len(chunk)) // (20 * 1048576):
                        log("  %s %d/%d MB" % (name, got // 1048576, total // 1048576))
            os.replace(part, dst)
            log("done %s (%d MB)" % (name, os.path.getsize(dst) // 1048576))
            return dst
        except Exception as e:
            log("  attempt %d for %s failed: %r" % (attempt, name, e))
            time.sleep(5)
    raise RuntimeError("download failed: " + name)

def extract(zip_path, expected_dir, top_dir=None):
    if os.path.exists(expected_dir) and os.listdir(expected_dir):
        log("skip extract %s" % expected_dir)
        return
    log("extract %s -> %s" % (os.path.basename(zip_path), expected_dir))
    tmp = expected_dir + ".tmp"
    if os.path.exists(tmp):
        shutil.rmtree(tmp)
    os.makedirs(tmp)
    with zipfile.ZipFile(zip_path) as z:
        z.extractall(tmp)
    entries = os.listdir(tmp)
    if len(entries) == 1 and os.path.isdir(os.path.join(tmp, entries[0])):
        src = os.path.join(tmp, entries[0])
    else:
        src = tmp
    if os.path.exists(expected_dir):
        shutil.rmtree(expected_dir)
    os.makedirs(os.path.dirname(expected_dir), exist_ok=True)
    shutil.move(src, expected_dir)
    if os.path.exists(tmp):
        shutil.rmtree(tmp, ignore_errors=True)
    log("extracted -> %s" % expected_dir)

def main():
    log("=== toolchain setup start, python %s ===" % sys.version.split()[0])
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as ex:
        futs = [ex.submit(download, n, u) for n, u in FILES.items()]
        for f in concurrent.futures.as_completed(futs):
            f.result()
    sdk = os.path.join(TC, "sdk")
    jobs = [
        ("jdk17.zip", os.path.join(TC, "jdk17")),
        ("gradle-8.7.zip", os.path.join(TC, "gradle-8.7")),
        ("commandlinetools.zip", os.path.join(sdk, "cmdline-tools", "latest")),
        ("platform-tools.zip", os.path.join(sdk, "platform-tools")),
        ("platform-34.zip", os.path.join(sdk, "platforms", "android-34")),
        ("build-tools-34.zip", os.path.join(sdk, "build-tools", "34.0.0")),
        ("ndk-r27c.zip", os.path.join(sdk, "ndk", "27.2.12479018")),
        ("cmake-3.22.1.zip", os.path.join(sdk, "cmake", "3.22.1")),
    ]
    for name, target in jobs:
        extract(os.path.join(DL, name), target)

    # SDK license acceptance artifacts (so AGP never blocks on licenses)
    lic = os.path.join(sdk, "licenses")
    os.makedirs(lic, exist_ok=True)
    with open(os.path.join(lic, "android-sdk-license"), "w") as f:
        f.write("\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n8933bad161af4178b1185f9f37e56a063b6fdb0a\n")
    with open(os.path.join(lic, "android-sdk-preview-license"), "w") as f:
        f.write("\n84831b9409646a918e30573bab4c9c91346d8abd\n")

    log("=== verify ===")
    for p in [os.path.join(TC, "jdk17", "bin", "java.exe"),
              os.path.join(sdk, "platform-tools", "adb.exe"),
              os.path.join(sdk, "ndk", "27.2.12479018", "ndk-build.cmd"),
              os.path.join(sdk, "cmake", "3.22.1", "bin", "cmake.exe"),
              os.path.join(sdk, "platforms", "android-34", "android.jar"),
              os.path.join(sdk, "build-tools", "34.0.0", "aapt2.exe"),
              os.path.join(TC, "gradle-8.7", "bin", "gradle.bat")]:
        log(("OK   " if os.path.exists(p) else "MISS ") + p)
    log("=== toolchain setup finished ===")

if __name__ == "__main__":
    try:
        main()
    except Exception:
        log("FATAL:\n" + traceback.format_exc())
        sys.exit(1)
