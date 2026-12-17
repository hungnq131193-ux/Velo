#!/usr/bin/env python3
"""
Pure Native Android Build Pipeline for Velo Browser (`com.velo.browser`):
1. Runs all 9 pure-Java & Android-API unit test suites.
2. Ensures unified launcher icons across all 5 mipmap densities + adaptive v26.
3. Compiles Android resources (`aapt2 compile`) & links `AndroidManifest.xml` (`aapt2 link`)
   injecting exact `VERSION` (`versionName` & `versionCode`) and `minSdkVersion 24`.
4. Compiles Java 8 bytecode (`javac`) -> `classes.dex` (`d8 --min-api 24`).
5. Aligns (`zipalign`) & signs (`apksigner`) using environment/GitHub Secrets keystore
   (or ephemeral random debug keystore when secrets are unset — zero hardcoded passwords).
"""
import base64
import glob
import os
import secrets
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))


def find_sdk():
    for cand in [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        "/root/Android/Sdk",
        "/usr/local/lib/android/sdk",
    ]:
        if cand and os.path.isdir(cand):
            return cand
    raise RuntimeError("Android SDK not found")


def find_build_tools(sdk):
    env_bt = os.environ.get("ANDROID_BUILD_TOOLS")
    if env_bt and os.path.isdir(env_bt):
        return env_bt
    versions = sorted(glob.glob(os.path.join(sdk, "build-tools", "*")))
    if not versions:
        raise RuntimeError("No Android build-tools found under " + sdk)
    return versions[-1]


def find_android_jar(sdk):
    env_jar = os.environ.get("ANDROID_JAR")
    if env_jar and os.path.isfile(env_jar):
        return env_jar
    for api in ("android-35", "android-36", "android-34"):
        p = os.path.join(sdk, "platforms", api, "android.jar")
        if os.path.isfile(p):
            return p
    jars = sorted(glob.glob(os.path.join(sdk, "platforms", "android-*", "android.jar")))
    if not jars:
        raise RuntimeError("No android.jar found under " + sdk)
    return jars[-1]


def find_r8_jar(sdk, bt):
    for cand in (
        os.path.join(bt, "lib", "d8.jar"),
        os.path.join(sdk, "cmdline-tools", "latest", "lib", "r8.jar"),
    ):
        if cand and os.path.isfile(cand):
            return cand
    return None


def pack_classes_jar(classes_dir, out_jar):
    with zipfile.ZipFile(out_jar, "w", compression=zipfile.ZIP_STORED) as zf:
        for cls_file in sorted(glob.glob(os.path.join(classes_dir, "**", "*.class"), recursive=True)):
            arcname = os.path.relpath(cls_file, classes_dir).replace(os.sep, "/")
            zf.write(cls_file, arcname)


def compute_version_code(ver_str):
    parts = [int(x) for x in ver_str.split(".")[:3]]
    while len(parts) < 3:
        parts.append(0)
    return parts[0] * 10000 + parts[1] * 100 + parts[2]


def run(cmd, cwd=ROOT):
    print(">>", " ".join(cmd), flush=True)
    subprocess.check_call(cmd, cwd=cwd)


def resolve_signing_credentials(build_dir):
    ks_b64 = os.environ.get("VELO_KEYSTORE_BASE64", "").strip()
    ks_file = os.environ.get("VELO_KEYSTORE_FILE", "").strip()
    ks_pass = os.environ.get("VELO_KEYSTORE_PASSWORD", "").strip()
    ks_alias = os.environ.get("VELO_KEY_ALIAS", "").strip()
    key_pass = os.environ.get("VELO_KEY_PASSWORD", "").strip() or ks_pass

    if ks_b64 and ks_pass and ks_alias:
        decoded_path = os.path.join(build_dir, "release-secret.jks")
        with open(decoded_path, "wb") as f:
            f.write(base64.b64decode(ks_b64))
        os.chmod(decoded_path, 0o600)
        return decoded_path, ks_alias, ks_pass, key_pass, "release-secret"

    if ks_file and os.path.isfile(ks_file) and ks_pass and ks_alias:
        return ks_file, ks_alias, ks_pass, key_pass, "release-file"

    # Ephemeral random debug keystore for local dev / PR checks (never stored in git)
    eph_ks = os.path.join(build_dir, "debug-ephemeral.jks")
    eph_pass = secrets.token_urlsafe(24)
    eph_alias = "velo_ephemeral"
    subprocess.check_call(
        [
            "keytool",
            "-genkeypair",
            "-v",
            "-keystore",
            eph_ks,
            "-storetype",
            "PKCS12",
            "-alias",
            eph_alias,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "365",
            "-storepass",
            eph_pass,
            "-keypass",
            eph_pass,
            "-dname",
            "CN=Velo Ephemeral Build, O=Velo",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return eph_ks, eph_alias, eph_pass, eph_pass, "ephemeral-debug"


def main():
    os.chdir(ROOT)
    version = os.environ.get("VELO_VERSION", "").strip()
    if not version:
        with open(os.path.join(ROOT, "VERSION"), encoding="utf-8") as f:
            version = f.read().strip()
    version_code = str(compute_version_code(version))

    sdk = find_sdk()
    bt = find_build_tools(sdk)
    android_jar = find_android_jar(sdk)
    aapt2 = os.path.join(bt, "aapt2")
    d8 = os.path.join(bt, "d8")
    zipalign = os.path.join(bt, "zipalign")
    apksigner = os.path.join(bt, "apksigner")

    build_dir = os.path.join(ROOT, "build")
    test_cls = os.path.join(build_dir, "test-classes")
    gen_src = os.path.join(build_dir, "gen-src")
    gen_assets = os.path.join(build_dir, "gen-assets")
    aapt2_pg = os.path.join(build_dir, "aapt2-rules.pro")
    res_flat_zip = os.path.join(build_dir, "compiled-res.zip")
    and_cls = os.path.join(build_dir, "android-classes")
    dex_dir = os.path.join(build_dir, "dex")
    out_dir = os.path.join(ROOT, "out")

    shutil.rmtree(build_dir, ignore_errors=True)
    for d in (test_cls, gen_src, gen_assets, and_cls, dex_dir, out_dir):
        os.makedirs(d, exist_ok=True)

    print("[1/5] Generating unified launcher icons & running all 9 TDD unit test suites...", flush=True)
    run([sys.executable, "-B", "scripts/generate_launcher_icons.py"])

    app_sources = sorted(glob.glob("app/src/**/*.java", recursive=True))
    test_sources = sorted(glob.glob("app/test/com/velo/browser/*Test.java"))
    assert len(test_sources) >= 9, f"Expected >= 9 unit test suites, found {len(test_sources)}"

    run(
        [
            "javac",
            "-encoding",
            "UTF-8",
            "-source",
            "1.8",
            "-target",
            "1.8",
            "-bootclasspath",
            android_jar,
            "-d",
            test_cls,
        ]
        + app_sources
        + test_sources
    )
    cp = test_cls + os.pathsep + android_jar
    bundled_idx = os.path.join(gen_assets, "shields_index.bin")
    run(
        [
            "java",
            "-ea",
            "-cp",
            cp,
            "com.velo.browser.ShieldsEngine",
            "--build-bundled-index",
            os.path.join("app", "assets", "shields_rules.txt"),
            bundled_idx,
        ]
    )
    for ts in test_sources:
        cls_name = "com.velo.browser." + os.path.splitext(os.path.basename(ts))[0]
        run(["java", "-ea", "-cp", cp, cls_name])

    print(f"[2/5] Compiling resources & linking AndroidManifest (v{version}, code={version_code}, minSdk=24)...", flush=True)
    run([aapt2, "compile", "--dir", "app/res", "-o", res_flat_zip])
    unsigned_apk = os.path.join(build_dir, "velo-unsigned.apk")
    run(
        [
            aapt2,
            "link",
            "-I",
            android_jar,
            "--manifest",
            "app/AndroidManifest.xml",
            "-A",
            "app/assets",
            "-A",
            gen_assets,
            "--java",
            gen_src,
            "--proguard",
            aapt2_pg,
            "--min-sdk-version",
            "24",
            "--target-sdk-version",
            "35",
            "--version-code",
            version_code,
            "--version-name",
            version,
            "-o",
            unsigned_apk,
            res_flat_zip,
        ]
    )

    use_r8 = os.environ.get("VELO_DISABLE_R8", "").strip() not in ("1", "true", "yes")
    r8_jar = find_r8_jar(sdk, bt) if use_r8 else None
    pg_file = os.path.join(ROOT, "proguard-velo.pro")
    mode_label = "R8 shrink+optimize" if (r8_jar and os.path.isfile(pg_file)) else "d8"
    print(f"[3/5] Compiling Android Java modules -> classes.dex ({mode_label}, --min-api 24)...", flush=True)
    r_sources = sorted(glob.glob(os.path.join(gen_src, "**", "*.java"), recursive=True))
    run(
        [
            "javac",
            "-encoding",
            "UTF-8",
            "-source",
            "1.8",
            "-target",
            "1.8",
            "-bootclasspath",
            android_jar,
            "-d",
            and_cls,
        ]
        + app_sources
        + r_sources
    )
    if r8_jar and os.path.isfile(pg_file):
        app_jar = os.path.join(build_dir, "app-classes.jar")
        pack_classes_jar(and_cls, app_jar)
        r8_cmd = [
            "java",
            "-cp",
            r8_jar,
            "com.android.tools.r8.R8",
            "--release",
            "--min-api",
            "24",
            "--lib",
            android_jar,
            "--pg-conf",
            aapt2_pg,
            "--pg-conf",
            pg_file,
            "--output",
            dex_dir,
            app_jar,
        ]
        run(r8_cmd)
    else:
        compiled_classes = sorted(glob.glob(os.path.join(and_cls, "**", "*.class"), recursive=True))
        run([d8, "--lib", android_jar, "--min-api", "24", "--output", dex_dir] + compiled_classes)

    print("[4/5] Packaging classes.dex into APK...", flush=True)
    dex_path = os.path.join(dex_dir, "classes.dex")
    with zipfile.ZipFile(unsigned_apk, "a") as zf:
        zf.write(dex_path, "classes.dex", compress_type=zipfile.ZIP_DEFLATED)

    print("[5/5] Zipaligning & signing APK...", flush=True)
    aligned_apk = os.path.join(build_dir, "velo-aligned.apk")
    out_apk = os.path.join(out_dir, f"Velo-{version}-vi.apk")
    run([zipalign, "-f", "-p", "4", unsigned_apk, aligned_apk])

    ks_path, ks_alias, ks_pass, key_pass, sign_mode = resolve_signing_credentials(build_dir)
    subprocess.check_call(
        [
            apksigner,
            "sign",
            "--ks",
            ks_path,
            "--ks-key-alias",
            ks_alias,
            "--ks-pass",
            f"pass:{ks_pass}",
            "--key-pass",
            f"pass:{key_pass}",
            "--out",
            out_apk,
            aligned_apk,
        ]
    )
    if sign_mode in ("release-secret", "ephemeral-debug") and os.path.dirname(ks_path) == build_dir:
        try:
            os.remove(ks_path)
        except OSError:
            pass
    print(f"SIGNED_MODE={sign_mode}")
    print(f"BUILD_SUCCESS: {out_apk} ({os.path.getsize(out_apk) / (1024 * 1024):.2f} MB)")


if __name__ == "__main__":
    sys.exit(main() or 0)
