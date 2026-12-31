"""Portable guards and opt-in real SDK/age test fixtures for trial packaging."""
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import trial_package as trial


class TrialGuardsTest(unittest.TestCase):
    def test_recipient_and_sha_are_unambiguous(self):
        for bad in ("", "ssh-ed25519 AAAA", "AGE-SECRET-KEY-1fake", "age1" + "a" * 57,
                    "age1" + "a" * 58 + "\n", "age1" + "a" * 58 + " age1" + "b" * 58):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    trial.validate_recipient(bad)
        trial.validate_recipient("age1" + "a" * 58)  # syntax only; real age verifies checksum
        for bad in ("main", "dev/plugins", "deadbeef", "a" * 39, "g" * 40):
            with self.assertRaises(ValueError):
                trial.validate_sha(bad)

    def test_strict_identity_and_single_signer(self):
        version, code = trial.expected_identity()
        good = f"package: name='{trial.BASE['package']}' versionCode='{code}' versionName='{version}'\nnative-code: 'arm64-v8a'\n"
        trial.check_badging(good, version)
        for bad in (good.replace(trial.BASE["package"], "other.app"), good.replace(str(code), "1"),
                    good.replace(version, "1.2.3"), good.replace("'arm64-v8a'", "'x86_64'"),
                    good.replace("'arm64-v8a'", "'arm64-v8a' 'x86_64'"), good + good):
            with self.assertRaises(ValueError):
                trial.check_badging(bad, version)
        fingerprint = "a" * 64
        signed = ("Verifies\nVerified using v2 scheme (APK Signature Scheme v2): true\n"
                  f"Number of signers: 1\nSigner #1 certificate SHA-256 digest: {fingerprint}\n")
        self.assertEqual(trial.parse_signer(signed), fingerprint)
        for invalid in (signed.replace("Number of signers: 1", "Number of signers: 2"),
                        signed.replace(fingerprint, trial.BASE["signer"]), signed.replace("true", "false"),
                        signed + f"Signer #2 certificate SHA-256 digest: {'b' * 64}\n"):
            with self.assertRaises(ValueError):
                trial.parse_signer(invalid)

    def test_existing_output_and_wrong_ref_fail_before_signing(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apk = root / "unsigned.apk"
            apk.write_bytes(b"dummy")
            output = root / "trial.zip.age"
            output.write_bytes(b"preserve")
            version, _ = trial.expected_identity()
            with self.assertRaises((ValueError, FileExistsError)):
                trial.seal(apk, output, "age1" + "a" * 58, root, "a" * 40, version, checkout=root)
            self.assertEqual(output.read_bytes(), b"preserve")
            with patch.object(trial, "command") as call:
                call.return_value = b"refs/heads/main\n"
                with self.assertRaises(ValueError):
                    trial.check_checkout(root, "a" * 40, env={})

    def test_ci_requires_explicit_owner_dev_dispatch(self):
        sha = "a" * 40
        owner = trial.BASE["repository"].split("/")[0]
        valid = {
            "GITHUB_ACTIONS": "true", "GITHUB_REPOSITORY": trial.BASE["repository"],
            "GITHUB_REF": "refs/heads/dev/plugins", "GITHUB_EVENT_NAME": "workflow_dispatch",
            "GITHUB_SHA": sha, "GITHUB_ACTOR": owner, "GITHUB_TRIGGERING_ACTOR": owner,
            "GITHUB_RUN_ATTEMPT": "1", "RIKKA_TRIAL_DEVICE_RESULT": "success",
        }
        for key, bad in [
            ("GITHUB_REPOSITORY", "other/repo"), ("GITHUB_REF", "refs/heads/main"),
            ("GITHUB_REF", "refs/heads/updates"), ("GITHUB_EVENT_NAME", "push"),
            ("GITHUB_EVENT_NAME", "schedule"), ("GITHUB_SHA", "b" * 40),
            ("GITHUB_ACTOR", "other"), ("GITHUB_TRIGGERING_ACTOR", "other"),
            ("GITHUB_RUN_ATTEMPT", "2"), ("GITHUB_RUN_ATTEMPT", ""),
            ("RIKKA_TRIAL_DEVICE_RESULT", "failure"), ("RIKKA_TRIAL_DEVICE_RESULT", "cancelled"),
            ("RIKKA_TRIAL_DEVICE_RESULT", "skipped"), ("RIKKA_TRIAL_DEVICE_RESULT", ""),
        ]:
            with self.subTest(key=key, bad=bad), patch.object(trial, "command") as call:
                with self.assertRaises(ValueError):
                    trial.check_checkout(ROOT, sha, env={**valid, key: bad})
                call.assert_not_called()
        with patch.object(trial, "command", side_effect=[sha.encode(), b""]) as call:
            trial.check_checkout(ROOT, sha, env=valid)
            self.assertEqual(call.call_count, 2)

    def test_failed_device_gate_cannot_create_ciphertext(self):
        sha = "a" * 40
        owner = trial.BASE["repository"].split("/")[0]
        env = {
            "GITHUB_ACTIONS": "true", "GITHUB_REPOSITORY": trial.BASE["repository"],
            "GITHUB_REF": "refs/heads/dev/plugins", "GITHUB_EVENT_NAME": "workflow_dispatch",
            "GITHUB_SHA": sha, "GITHUB_ACTOR": owner, "GITHUB_TRIGGERING_ACTOR": owner,
            "GITHUB_RUN_ATTEMPT": "1",
        }
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apk = root / "unsigned.apk"; apk.write_bytes(b"not used")
            output = root / "trial.zip.age"
            version, _ = trial.expected_identity()
            for result in ("failure", "cancelled", "skipped", None):
                with self.subTest(device=result), patch.dict(os.environ, env, clear=True), patch.object(trial, "command") as call:
                    if result is not None:
                        os.environ["RIKKA_TRIAL_DEVICE_RESULT"] = result
                    with self.assertRaises(ValueError):
                        trial.seal(apk, output, "age1" + "a" * 58, root, sha, version, checkout=root)
                    call.assert_not_called()  # even git, keytool and age must not run
                    self.assertFalse(output.exists())

    def test_trial_upload_is_downstream_of_device_and_build_checks(self):
        # A source-level guard for the reviewed workflow topology. This does not
        # pretend to dispatch a real GitHub run or produce an actual trial APK.
        workflow = (ROOT / ".github/workflows/release.yml").read_text(encoding="utf-8")
        build = re.search(r"(?ms)^  build:\n(.*?)(?=^  [a-z][a-z0-9_-]*:\n|\Z)", workflow)
        self.assertIsNotNone(build)
        steps = build.group(1)
        self.assertRegex(steps, r"(?m)^    needs: \[check, device\]$")
        self.assertRegex(steps, r"(?m)^    if: .*needs[.]device[.]result == 'success'")
        self.assertRegex(steps, r"(?m)^    if: .*needs[.]check[.]result == 'success'")
        self.assertRegex(workflow.split("\njobs:", 1)[0], r"(?m)^permissions:\n  contents: read$")
        self.assertNotIn("contents: write", steps)
        self.assertNotIn("continue-on-error:", steps)
        self.assertIn("RIKKA_TRIAL_DEVICE_RESULT: ${{ needs.device.result }}", steps)
        ordered = ["python3 ../tools/test_reports.py", "Verify package and release identity",
                   "tools/trial_package.py seal", "path: trial.zip.age"]
        positions = [steps.index(item) for item in ordered]
        self.assertEqual(positions, sorted(positions))
        self.assertEqual(workflow.count("path: trial.zip.age"), 1)
        # Both sealer and upload must be scoped independently to the exact
        # manually requested development operation; no implicit always()/write path.
        seal_step = steps.split("- name: Seal temporary-signer trial for one recipient", 1)[1].split("- uses: actions/upload-artifact@", 1)[0]
        upload_step = steps.split("- name: Seal temporary-signer trial for one recipient", 1)[1].split("- uses: actions/upload-artifact@", 1)[1].split("- uses: actions/upload-artifact@", 1)[0]
        for step in (seal_step, upload_step):
            condition = re.search(r"(?m)^        if: (.+)$", step)
            self.assertIsNotNone(condition)
            for guard in ("github.event_name == 'workflow_dispatch'", "github.ref == 'refs/heads/dev/plugins'",
                          "github.repository == 'AgonyTany/RikkaHub-Mod'", "github.actor == 'AgonyTany'",
                          "github.triggering_actor == 'AgonyTany'", "github.run_attempt == 1",
                          "needs.check.outputs.operation == 'trial'"):
                self.assertIn(guard, condition.group(1))
            self.assertNotIn("always()", condition.group(1))

    def test_zip_rejects_presigned_v1_and_duplicate_entries(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "fixture.apk"
            with zipfile.ZipFile(p, "w") as z:
                z.writestr("AndroidManifest.xml", b"fixture")
                z.writestr("META-INF/OLD.RSA", b"signature")
            with self.assertRaises(ValueError):
                trial.check_unsigned_zip(p)
            with zipfile.ZipFile(p, "w") as z:
                z.writestr("AndroidManifest.xml", b"fixture")
                with self.assertWarns(UserWarning):
                    z.writestr("AndroidManifest.xml", b"duplicate")
            with self.assertRaises(ValueError):
                trial.check_unsigned_zip(p)

    def test_envelope_digest_guard_precedes_decryption(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cipher = root / "trial.zip.age"
            cipher.write_bytes(b"bad cipher")
            output = root / "result"
            version, _ = trial.expected_identity()
            with self.assertRaises(ValueError):
                trial.inspect(cipher, root / "not_needed", output, root, "a" * 40, version, "0" * 64)
            self.assertFalse(output.exists())


# This suite is explicitly enabled with real build-tools, an SDK android.jar and age.
# It never reads any project credential. CI can run portable unit tests without an SDK.
if os.environ.get("RIKKA_TRIAL_REAL_TESTS") == "1":
    class RealTrialTest(unittest.TestCase):
        def setUp(self):
            self.tmp = tempfile.TemporaryDirectory(prefix="trial-real-")
            self.addCleanup(self.tmp.cleanup)
            self.root = Path(self.tmp.name)
            self.tools = Path(os.environ["RIKKA_TRIAL_BUILD_TOOLS"]).resolve()
            self.android = Path(os.environ["RIKKA_TRIAL_ANDROID_JAR"]).resolve()
            self.version, self.code = trial.expected_identity()
            def git(*args):
                return subprocess.check_output(["git", "-C", str(self.root), *args], text=True).strip()
            git("init", "-q", "-b", "dev/plugins")
            git("-c", "user.name=Test Fixture", "-c", "user.email=fixture@example.invalid",
                "commit", "--allow-empty", "-qm", "Trial SDK fixture")
            self.sha = git("rev-parse", "HEAD")
            env = {k:v for k,v in os.environ.items() if not k.startswith("GITHUB_")}
            self.patcher = patch.dict(os.environ, env, clear=True)
            self.patcher.start()
            self.addCleanup(self.patcher.stop)
            self.identity = self.root / "recipient.key"
            self.other = self.root / "other.key"
            for path in (self.identity, self.other):
                subprocess.run(["age-keygen", "-o", str(path)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            self.recipient = subprocess.check_output(["age-keygen", "-y", str(self.identity)], text=True).strip()

        def apk(self, name="unsigned.apk", package=None, version=None, code=None, abi="arm64-v8a"):
            path = self.root / name
            manifest = self.root / "AndroidManifest.xml"
            manifest.write_text(
                f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package or trial.BASE["package"]}" '
                f'android:versionCode="{code or self.code}" android:versionName="{version or self.version}">'
                '<uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35"/>'
                '<application android:label="Trial test fixture" android:hasCode="false"/></manifest>',
                encoding="utf-8")
            subprocess.run([str(self.tools / "aapt"), "package", "-f", "-M", str(manifest),
                            "-I", str(self.android), "-F", str(path)], check=True, capture_output=True)
            # ABI path fixture only (not an app or executable to install).
            with zipfile.ZipFile(path, "a") as z:
                z.writestr("lib/" + abi + "/libtrialfixture.so", b"trial fixture", compress_type=zipfile.ZIP_STORED)
            return path

        def seal(self, apk, output):
            return trial.seal(apk, output, self.recipient, self.tools, self.sha, self.version, checkout=self.root)

        def test_real_sign_encrypt_decrypt_and_verify(self):
            apk = self.apk()
            before = trial.digest(apk)
            cipher = self.root / "trial.zip.age"
            receipt = self.seal(apk, cipher)
            self.assertEqual(receipt["envelope_sha256"], trial.digest(cipher))
            self.assertEqual(before, trial.digest(apk))
            self.assertTrue(cipher.read_bytes().startswith(b"age-encryption.org/v1\n"))
            self.assertNotEqual(receipt["signer_sha256"], trial.BASE["signer"])
            output = self.root / "verified"
            verified = trial.inspect(cipher, self.identity, output, self.tools,
                                      self.sha, self.version, receipt["envelope_sha256"])
            self.assertEqual(verified, receipt)
            self.assertEqual(trial.digest(output / "trial.apk"), receipt["apk_sha256"])
            self.assertEqual(json.loads((output / "trial.json").read_text())["candidate_sha"], self.sha)
            self.assertFalse(list(self.root.glob("*.p12")))
            with self.assertRaises(ValueError):
                trial.inspect(cipher, self.other, self.root / "wrong", self.tools,
                              self.sha, self.version, receipt["envelope_sha256"])
            self.assertFalse((self.root / "wrong").exists())
            altered = self.root / "tampered.age"
            data = bytearray(cipher.read_bytes());data[-3] ^= 1;altered.write_bytes(data)
            with self.assertRaises(ValueError):
                trial.inspect(altered, self.identity, self.root / "tampered-out", self.tools,
                              self.sha, self.version, trial.digest(altered))
            self.assertFalse((self.root / "tampered-out").exists())
            with self.assertRaises(ValueError):
                self.seal(output / "trial.apk", self.root / "resign.zip.age")

        def test_identity_mismatch_rejects_before_output(self):
            for changes in ({"package": "wrong.application"}, {"version": "1.0.0"},
                            {"code": 1}, {"abi": "x86_64"}):
                apk = self.apk(**changes)
                output = self.root / "trial.zip.age"
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    self.seal(apk, output)
                self.assertFalse(output.exists())
            apk = self.apk()
            with self.assertRaises(ValueError):
                trial.seal(apk, self.root / "trial.zip.age", self.recipient, self.tools,
                           "0" * 40, self.version, checkout=self.root)
            self.assertFalse((self.root / "trial.zip.age").exists())
            with self.assertRaises(ValueError):
                trial.seal(apk, self.root / "trial.zip.age", "age1" + "a" * 58, self.tools,
                           self.sha, self.version, checkout=self.root)
            self.assertFalse((self.root / "trial.zip.age").exists())


if __name__ == "__main__":
    unittest.main()
