#!/usr/bin/env python3
"""PatronHubDevs Release Integrity utility (standard v1). Python 3.8+, standard library only; apksigner (Android build-tools) is needed for the certificate.

  generate  --apk app-release.apk --out release-manifest.json [--channel release]
  verify    --manifest release-manifest.json --apk app-release.apk

Run `generate` on the FINAL SIGNED APK (after assembleRelease and signing), publish the manifest through an official channel that is separate from the APK, and run
`verify` on any downloaded copy. Nothing here reads or writes keys or passwords. The certificate fingerprint comes from `apksigner verify --print-certs`; with
--cert-sha256 you can supply it yourself (for tests, or when apksigner is not installed). Exit codes: 0 verified, 2 hash mismatch, 3 signature mismatch, 4 manifest
missing, 5 invalid APK, 6 manifest invalid / for another app or version, 7 certificate could not be determined (NOT verified).
"""
import argparse, glob, hashlib, json, os, re, subprocess, sys, zipfile
from datetime import datetime, timezone

PUBLISHER = "PatronHubDevs IT Services"
KEYS = ("publisher", "appName", "packageId", "versionName", "versionCode", "apkFile", "apkSha256", "signingCertSha256", "buildTimestampUtc", "channel")
ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
HEX64 = re.compile(r"^[0-9a-f]{64}$")

def norm_hex(s):
    s = re.sub(r"[\s:]", "", (s or "").lower())
    return s if HEX64.match(s) else None

def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def is_apk(path):
    try:
        with zipfile.ZipFile(path) as z:
            return "AndroidManifest.xml" in z.namelist()
    except (zipfile.BadZipFile, OSError):
        return False

def sdk_tool(name):
    """Newest build-tools/<ver>/<name>[.bat], else PATH."""
    exts = (".bat", ".exe", "") if os.name == "nt" else ("",)
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        base = os.environ.get(var)
        if base:
            for d in sorted(glob.glob(os.path.join(base, "build-tools", "*")), reverse=True):
                for e in exts:
                    p = os.path.join(d, name + e)
                    if os.path.isfile(p):
                        return p
    for d in os.environ.get("PATH", "").split(os.pathsep):
        for e in exts:
            p = os.path.join(d, name + e)
            if d and os.path.isfile(p):
                return p
    return None

def cert_sha256(apk, override):
    if override:
        v = norm_hex(override)
        if not v: sys.exit("--cert-sha256 is not a 64-digit SHA-256")
        return v
    tool = sdk_tool("apksigner")
    if not tool:
        return None
    r = subprocess.run([tool, "verify", "--print-certs", apk], capture_output=True, text=True)
    if r.returncode != 0:
        return None            # apksigner says the signature does not verify: no fingerprint is trusted
    m = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F:]+)", r.stdout)
    return norm_hex(m.group(1)) if m else None

def apk_identity(apk, a):
    """package / versionName / versionCode / label: command line first, then aapt2 on the APK, then the project's build files (with a warning)."""
    ident = {"packageId": a.package, "versionName": a.version_name, "versionCode": a.version_code, "appName": a.app_name}
    if all(ident.values()):
        ident["versionCode"] = int(ident["versionCode"])
        return ident
    aapt = sdk_tool("aapt2")
    if aapt:
        out = subprocess.run([aapt, "dump", "badging", apk], capture_output=True, text=True).stdout
        m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
        l = re.search(r"application-label:'([^']*)'", out)
        if m:
            ident["packageId"] = ident["packageId"] or m.group(1)
            ident["versionCode"] = ident["versionCode"] or int(m.group(2))
            ident["versionName"] = ident["versionName"] or m.group(3)
        if l: ident["appName"] = ident["appName"] or l.group(1)
    if not all(ident.values()):
        try:
            with open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8") as f: g = f.read()
            ident["packageId"] = ident["packageId"] or re.search(r'applicationId\s*=\s*"([^"]+)"', g).group(1)
            ident["versionName"] = ident["versionName"] or re.search(r'versionName\s*=\s*"([^"]+)"', g).group(1)
            ident["versionCode"] = ident["versionCode"] or int(re.search(r"versionCode\s*=\s*(\d+)", g).group(1))
            with open(os.path.join(ROOT, "app", "src", "main", "res", "values", "strings.xml"), encoding="utf-8") as f: s = f.read()
            ident["appName"] = ident["appName"] or re.search(r'name="app_name">([^<]+)<', s).group(1)
            print("WARNING: aapt2 not found; package/version/name were taken from the project's build files, not read from the APK.", file=sys.stderr)
        except (OSError, AttributeError):
            pass
    missing = [k for k, v in ident.items() if not v]
    if missing:
        sys.exit("BLOCKED: cannot determine %s. Install Android build-tools (aapt2) or pass --package --version-name --version-code --app-name." % ", ".join(missing))
    ident["versionCode"] = int(ident["versionCode"])
    return ident

def cmd_generate(a):
    if not os.path.isfile(a.apk) or not is_apk(a.apk):
        print("INVALID APK"); return 5
    cert = cert_sha256(a.apk, a.cert_sha256)
    if not cert:
        sys.exit("BLOCKED: no verified signing certificate. Pass a SIGNED release APK, make apksigner (Android build-tools) available via ANDROID_HOME, or use --cert-sha256. Unsigned or debug-signed output is not an official release.")
    ident = apk_identity(a.apk, a)
    m = {"schemaVersion": 1, "publisher": a.publisher, "appName": ident["appName"], "packageId": ident["packageId"], "versionName": ident["versionName"],
         "versionCode": ident["versionCode"], "apkFile": os.path.basename(a.apk), "apkSha256": sha256_file(a.apk), "signingCertSha256": cert,
         "buildTimestampUtc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "channel": a.channel}
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(m, f, indent=2, ensure_ascii=False); f.write("\n")
    print("Wrote %s\n  %s\n  APK SHA-256  %s\n  cert SHA-256 %s" % (a.out, m["apkFile"], m["apkSha256"], cert))
    return 0

def load_manifest(path):
    try:
        with open(path, encoding="utf-8") as f:
            m = json.load(f)
    except FileNotFoundError:
        return None, "MANIFEST MISSING", 4
    except (ValueError, OSError):
        return None, "MANIFEST INVALID", 6
    ok = isinstance(m, dict) and all(k in m for k in KEYS) and norm_hex(m.get("apkSha256")) and norm_hex(m.get("signingCertSha256")) and isinstance(m.get("versionCode"), int)
    return (m, None, 0) if ok else (None, "MANIFEST INVALID", 6)

def cmd_verify(a):
    m, err, code = load_manifest(a.manifest)
    if err:
        print(err); return code
    if not os.path.isfile(a.apk) or not is_apk(a.apk):
        print("INVALID APK"); return 5
    if sha256_file(a.apk) != norm_hex(m["apkSha256"]):
        print("HASH MISMATCH"); return 2
    cert = cert_sha256(a.apk, a.cert_sha256)
    if not cert:
        print("NOT VERIFIED: the hash matches but the signing certificate could not be determined (apksigner missing, or the signature does not verify)."); return 7
    if cert != norm_hex(m["signingCertSha256"]):
        print("SIGNATURE MISMATCH"); return 3
    print("VERIFIED — HASH AND SIGNATURE MATCH\n  %s  %s %s (%s)" % (m["apkFile"], m["packageId"], m["versionName"], m["channel"]))
    return 0

def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    g = sub.add_parser("generate"); g.add_argument("--apk", required=True); g.add_argument("--out", required=True); g.add_argument("--channel", default="release")
    g.add_argument("--publisher", default=PUBLISHER); g.add_argument("--package"); g.add_argument("--version-name"); g.add_argument("--version-code"); g.add_argument("--app-name"); g.add_argument("--cert-sha256")
    v = sub.add_parser("verify"); v.add_argument("--manifest", required=True); v.add_argument("--apk", required=True); v.add_argument("--cert-sha256")
    a = p.parse_args(argv)
    return cmd_generate(a) if a.cmd == "generate" else cmd_verify(a)

if __name__ == "__main__":
    sys.exit(main())
