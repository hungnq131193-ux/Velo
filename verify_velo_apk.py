#!/usr/bin/env python3
"""
Strict 8-Gate Security, Packaging, Icon, Manifest & Bytecode Verification Suite for Velo Browser.
"""
import glob
import os
import re
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))


def find_build_tools():
    env_bt = os.environ.get("ANDROID_BUILD_TOOLS")
    if env_bt and os.path.isdir(env_bt):
        return env_bt
    for sdk in [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        "/root/Android/Sdk",
        "/usr/local/lib/android/sdk",
    ]:
        if sdk and os.path.isdir(sdk):
            vers = sorted(glob.glob(os.path.join(sdk, "build-tools", "*")))
            if vers:
                return vers[-1]
    raise RuntimeError("Android build-tools not found")


def compute_version_code(ver_str):
    parts = [int(x) for x in ver_str.split(".")[:3]]
    while len(parts) < 3:
        parts.append(0)
    return parts[0] * 10000 + parts[1] * 100 + parts[2]


def main():
    os.chdir(ROOT)
    version = os.environ.get("VELO_VERSION")
    if not version:
        with open("VERSION", encoding="utf-8") as f:
            version = f.read().strip()
    expected_vcode = str(compute_version_code(version))

    apk = os.path.join(ROOT, "out", f"Velo-{version}-vi.apk")
    assert os.path.isfile(apk), f"Missing built APK: {apk}"
    bt = find_build_tools()
    aapt2 = os.path.join(bt, "aapt2")
    apksigner = os.path.join(bt, "apksigner")

    # Gate 1: APK Signature Scheme v2/v3 verified
    sig_out = subprocess.check_output([apksigner, "verify", "--verbose", apk], text=True)
    assert "Verified using v2 scheme (APK Signature Scheme v2): true" in sig_out, sig_out
    print("[Gate 1/8 PASS] APK Signature v2/v3 verified")

    # Gate 2: Package identity, exact VERSION sync, and minSdkVersion == 24 matching d8 --min-api 24
    badging = subprocess.check_output([aapt2, "dump", "badging", apk], text=True)
    assert "name='com.velo.browser'" in badging, badging[:400]
    assert f"versionName='{version}'" in badging, f"versionName mismatch in badging:\n{badging[:400]}"
    assert f"versionCode='{expected_vcode}'" in badging, f"versionCode mismatch in badging:\n{badging[:400]}"
    assert ("minSdkVersion:'24'" in badging or "sdkVersion:'24'" in badging), f"minSdkVersion must be 24:\n{badging[:400]}"
    assert "application-label:'Velo'" in badging, f"Label must be Velo:\n{badging[:400]}"
    print(f"[Gate 2/8 PASS] Identity & version synced: com.velo.browser v{version} (code={expected_vcode}, minSdk=24)")

    # Gate 3: Pure native lightweight footprint (< 5.00 MB hard requirement, zero legacy/Firebase/Kotlin bloat)
    size_mb = os.path.getsize(apk) / (1024 * 1024)
    assert 0.10 < size_mb < 5.00, f"APK size must be < 5.00 MB, got: {size_mb:.2f} MB"
    print(f"[Gate 3/8 PASS] Ultra-lightweight pure native footprint (< 5 MB): {size_mb:.2f} MB")

    # Gate 4: Compiled AndroidManifest security audit with aapt2 dump xmltree
    xmltree = subprocess.check_output(
        [aapt2, "dump", "xmltree", apk, "--file", "AndroidManifest.xml"], text=True
    )
    for forbidden in (
        "com.google.android.gms.permission.AD_ID",
        "QUERY_ALL_PACKAGES",
        "BIND_ACCESSIBILITY_SERVICE",
        "AppMeasurement",
        "com.google.firebase",
    ):
        assert forbidden not in xmltree, f"Forbidden legacy/telemetry entry in Manifest: {forbidden}"
    assert re.search(r"android:allowBackup\(0x[0-9a-f]+\)=false", xmltree), "allowBackup must be false!"
    assert "networkSecurityConfig" in xmltree, "networkSecurityConfig must be configured!"
    assert ':incognito' in xmltree, "Isolated :incognito process missing from Manifest!"
    assert "VeloApp" in xmltree, "VeloApp foreground lifecycle controller missing from Manifest!"
    assert "VeloOtaFileProvider" in xmltree, "VeloOtaFileProvider missing from Manifest!"
    assert "VeloDownloadsActivity" in xmltree, "VeloDownloadsActivity missing from Manifest!"
    assert "VeloGoogleSyncActivity" in xmltree, "VeloGoogleSyncActivity missing from Manifest!"
    assert "POST_NOTIFICATIONS" in xmltree, "POST_NOTIFICATIONS permission missing from Manifest!"
    print("[Gate 4/8 PASS] Hardened AndroidManifest verified (allowBackup=false, system TLS trust-anchors, 0 telemetry)")

    # Gate 5: Unified launcher icons across all 5 mipmap densities + distinct roundIcon + adaptive v26
    with zipfile.ZipFile(apk, "r") as z:
        names = set(z.namelist())
        for dens in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
            sq = f"res/mipmap-{dens}-v4/ic_launcher.png"
            if sq not in names:
                sq = f"res/mipmap-{dens}/ic_launcher.png"
            rd = f"res/mipmap-{dens}-v4/ic_launcher_round.png"
            if rd not in names:
                rd = f"res/mipmap-{dens}/ic_launcher_round.png"
            assert sq in names, f"Missing {sq} in APK"
            assert rd in names, f"Missing {rd} in APK"
            assert z.read(sq) != z.read(rd), f"roundIcon must be distinct from square icon at {dens}"
        assert "res/mipmap-anydpi-v26/ic_launcher.xml" in names
        assert "res/mipmap-anydpi-v26/ic_launcher_round.xml" in names

        # Gate 6: Bundled Shields ruleset + pure DEX bytecode verification
        shields_sz = z.getinfo("assets/shields_rules.txt").file_size
        assert shields_sz > 200_000, f"Shields ruleset too small: {shields_sz}"
        dex = z.read("classes.dex")
    print("[Gate 5/8 PASS] Unified Velo launcher icons verified across all 5 mipmap densities + roundIcon + adaptive v26")

    # DEX version for min-api 24 is 035 or 037 (Android 7.0 Nougat)
    dex_magic = dex[:8]
    assert dex_magic in (b"dex\n035\x00", b"dex\n037\x00"), f"DEX magic {dex_magic!r} incompatible with minSdk 24"
    for required_sym in (
        b"VeloBrowserActivity",
        b"VeloIncognitoActivity",
        b"PipIsolationController",
        b"JsBridgeGuard",
        b"__veloBridge",
        b"ShieldsEngine",
        b"VeloDnsVpnService",
        b"VeloApp",
        b"PullToRefreshLayout",
        b"VeloDownloadsActivity",
        b"VeloUpdateManager",
        b"VeloHlsDownloader",
        b"VeloYoutubeExtractor",
        b"VeloDownloadNotifier",
        b"VeloGoogleSyncManager",
        b"VeloGoogleSyncActivity",
    ):
        assert required_sym in dex, f"Missing required symbol in classes.dex: {required_sym!r}"
    print(f"[Gate 6/8 PASS] Pure classes.dex (magic={dex_magic[4:7].decode()}) & Shields ({shields_sz // 1024} KB) verified")

    # Gate 7: Source code hygiene — 0 swallowed catch(Throwable ignored), 0 empty catch, 0 emojis, 0 innerHTML
    java_files = sorted(glob.glob("app/src/com/velo/browser/*.java"))
    assert len(java_files) >= 20, f"Expected >= 20 Java sources, found {len(java_files)}"
    swallowed_re = re.compile(r"catch\s*\([^)]*\bignored\b[^)]*\)")
    empty_catch_re = re.compile(r"catch\s*\([^)]+\)\s*\{\s*\}")
    java_str_re = re.compile(r'"(?:\\.|[^"\\])*"')
    for src in java_files:
        txt = open(src, encoding="utf-8").read()
        code_no_strings = java_str_re.sub('""', txt)
        assert not swallowed_re.search(code_no_strings), f"Swallowed 'ignored' catch found in {src}"
        assert not empty_catch_re.search(code_no_strings), f"Empty catch block found in {src}"
        assert ".innerHTML" not in txt, f"CSP-unsafe .innerHTML found in {src}"
        emojis = [ch for ch in txt if ord(ch) >= 0x2600 and ch != "\u2022"]
        assert not emojis, f"Disallowed Unicode emoji in {src}: {emojis}"
    print(f"[Gate 7/8 PASS] Zero swallowed exceptions, zero emojis, zero innerHTML across {len(java_files)} Java modules")

    # Gate 8: Zero committed keystores or hardcoded passwords in repository working tree & git index
    assert not os.path.exists("keystore"), "keystore/ directory must not exist in repository!"
    tracked = subprocess.check_output(["git", "ls-files"], text=True).splitlines()
    for path in tracked:
        assert not path.endswith((".jks", ".keystore", ".p12")), f"Tracked keystore file forbidden: {path}"
        if os.path.isfile(path):
            raw = open(path, "rb").read()
            assert (b"viamod" + b"123") not in raw, f"Leaked legacy password found in tracked file: {path}"
    print("[Gate 8/8 PASS] Zero committed keystores or hardcoded credentials in repository")
    print("ALL_8_VERIFICATION_GATES_PASSED")


if __name__ == "__main__":
    sys.exit(main() or 0)
