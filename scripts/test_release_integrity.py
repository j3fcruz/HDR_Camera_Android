"""Tests for release_integrity.py using SIMULATED APKs (a zip holding AndroidManifest.xml). They test the hash / manifest / status logic, NOT real APK signing:
the certificate fingerprint is injected with --cert-sha256. Run: python3 scripts/test_release_integrity.py"""
import contextlib, io, json, os, sys, tempfile, unittest, zipfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import release_integrity as ri

CERT = "ab" * 32; OTHER = "cd" * 32
ID = ["--package", "com.example.app", "--version-name", "2026.11.26.5", "--version-code", "26112605", "--app-name", "Example"]

def run(*args):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        try: rc = ri.main(list(args))
        except SystemExit as e: rc = e.code if isinstance(e.code, int) else 99; out.write(str(e.code))
    return rc, out.getvalue()

class T(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp(); self.apk = os.path.join(self.d, "app-release.apk"); self.man = os.path.join(self.d, "m.json")
        with zipfile.ZipFile(self.apk, "w") as z: z.writestr("AndroidManifest.xml", "x"); z.writestr("classes.dex", "dex" * 100)
    def w(self, path, data, mode="w"):
        with open(path, mode) as f: f.write(data)
    def gen(self): return run("generate", "--apk", self.apk, "--out", self.man, "--cert-sha256", CERT, *ID)
    def test_generate_then_verify(self):
        self.assertEqual(self.gen()[0], 0)
        with open(self.man) as f: m = json.load(f)
        self.assertEqual(m["apkSha256"], ri.sha256_file(self.apk)); self.assertEqual(m["signingCertSha256"], CERT)
        self.assertEqual(m["publisher"], "PatronHubDevs IT Services"); self.assertEqual(m["versionCode"], 26112605); self.assertTrue(set(ri.KEYS) <= set(m))
        rc, out = run("verify", "--manifest", self.man, "--apk", self.apk, "--cert-sha256", CERT); self.assertEqual(rc, 0); self.assertIn("VERIFIED", out)
    def test_modified_apk_rejected(self):
        self.gen()
        with zipfile.ZipFile(self.apk, "a") as z: z.writestr("evil.txt", "tampered")
        rc, out = run("verify", "--manifest", self.man, "--apk", self.apk, "--cert-sha256", CERT); self.assertEqual(rc, 2); self.assertIn("HASH MISMATCH", out)
    def test_other_certificate_rejected(self):
        self.gen(); rc, out = run("verify", "--manifest", self.man, "--apk", self.apk, "--cert-sha256", OTHER); self.assertEqual(rc, 3); self.assertIn("SIGNATURE MISMATCH", out)
    def test_manifest_missing_and_invalid(self):
        self.assertEqual(run("verify", "--manifest", os.path.join(self.d, "none.json"), "--apk", self.apk, "--cert-sha256", CERT)[0], 4)
        self.w(self.man, "{not json"); self.assertEqual(run("verify", "--manifest", self.man, "--apk", self.apk, "--cert-sha256", CERT)[0], 6)
        self.w(self.man, json.dumps({"publisher": "x"})); self.assertEqual(run("verify", "--manifest", self.man, "--apk", self.apk, "--cert-sha256", CERT)[0], 6)
    def test_invalid_apk(self):
        bad = os.path.join(self.d, "bad.apk"); self.w(bad, b"not a zip", "wb")
        self.assertEqual(run("generate", "--apk", bad, "--out", self.man, "--cert-sha256", CERT, *ID)[0], 5)
        self.gen(); self.assertEqual(run("verify", "--manifest", self.man, "--apk", bad, "--cert-sha256", CERT)[0], 5)
        nomanifest = os.path.join(self.d, "z.apk")
        with zipfile.ZipFile(nomanifest, "w") as z: z.writestr("a.txt", "x")
        self.assertEqual(run("verify", "--manifest", self.man, "--apk", nomanifest, "--cert-sha256", CERT)[0], 5)
    def test_no_certificate_is_not_verified(self):
        self.gen(); os.environ.pop("ANDROID_HOME", None); os.environ.pop("ANDROID_SDK_ROOT", None)
        old = os.environ.get("PATH"); os.environ["PATH"] = ""
        try: rc, out = run("verify", "--manifest", self.man, "--apk", self.apk)
        finally: os.environ["PATH"] = old
        self.assertEqual(rc, 7); self.assertNotIn("VERIFIED —", out)
    def test_generate_refuses_without_certificate(self):
        os.environ.pop("ANDROID_HOME", None); os.environ.pop("ANDROID_SDK_ROOT", None); old = os.environ.get("PATH"); os.environ["PATH"] = ""
        try: rc, out = run("generate", "--apk", self.apk, "--out", self.man, *ID)
        finally: os.environ["PATH"] = old
        self.assertNotEqual(rc, 0); self.assertFalse(os.path.exists(self.man))
    def test_hex_normalising(self):
        self.assertEqual(ri.norm_hex("AB:" * 31 + "AB"), "ab" * 32); self.assertIsNone(ri.norm_hex("zz")); self.assertIsNone(ri.norm_hex("ab" * 31))

if __name__ == "__main__":
    unittest.main(verbosity=2)
