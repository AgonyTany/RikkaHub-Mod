"""Ephemeral test-signer packaging, separate from the official signing/release path."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BASE = json.loads((ROOT / "baseline.json").read_text(encoding="utf-8"))
MAX_APK = 512 * 1024 * 1024
MAX_ENVELOPE = MAX_APK + 4 * 1024 * 1024
META_KEYS = {"schema", "purpose", "candidate_sha", "package", "version_name", "version_code",
             "abi", "apk_sha256", "signer_sha256"}
PURPOSE = "ephemeral-test-signer-not-an-upgrade"
RECIPIENT = re.compile(r"age1[023456789acdefghjklmnpqrstuvwxyz]{58}")
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_recipient(recipient):
    require(RECIPIENT.fullmatch(recipient), "exactly one native age X25519 public recipient is required")


def validate_sha(sha):
    require(SHA.fullmatch(sha), "full lowercase candidate commit SHA is required")


def validate_digest(value):
    require(isinstance(value, str) and DIGEST.fullmatch(value), "full lowercase SHA-256 digest is required")


def expected_identity():
    return f'{BASE["version"]}.{BASE["revision"]}', BASE["code"] * 100 + BASE["revision"]


def command(*args, data=None, env=None):
    # Never give signing helpers the workflow's repository/production secrets.
    child_env = {k: os.environ[k] for k in ("PATH", "HOME", "JAVA_HOME", "TMPDIR", "TEMP", "TMP", "SYSTEMROOT")
                 if k in os.environ}
    child_env.update({"LC_ALL": "C.UTF-8"})
    child_env.update(env or {})
    try:
        result = subprocess.run([str(a) for a in args], input=data, capture_output=True, env=child_env, timeout=300)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise ValueError(f"{Path(args[0]).name} was unavailable or timed out") from exc
    # Do not log commands' raw stderr/arguments (which may include private filesystem paths).
    require(result.returncode == 0, f"{Path(args[0]).name} failed")
    return result.stdout


def check_checkout(checkout, sha, env=None):
    validate_sha(sha)
    env = os.environ if env is None else env
    def git(*args):
        return command("git", "-C", checkout, *args).decode("utf-8").strip()
    if env.get("GITHUB_ACTIONS") == "true":
        owner = BASE["repository"].split("/")[0]
        require(env.get("GITHUB_REPOSITORY") == BASE["repository"] and env.get("GITHUB_REF") == "refs/heads/dev/plugins"
                and env.get("GITHUB_EVENT_NAME") == "workflow_dispatch" and env.get("GITHUB_SHA") == sha
                and env.get("GITHUB_ACTOR") == owner and env.get("GITHUB_TRIGGERING_ACTOR") == owner
                and env.get("GITHUB_RUN_ATTEMPT") == "1",
                "trial packaging requires the repository owner's explicit dev/plugins dispatch")
        require(env.get("RIKKA_TRIAL_DEVICE_RESULT") == "success",
                "trial packaging requires a successful device gate before signing or sealing")
    else:
        require(git("symbolic-ref", "HEAD") == "refs/heads/dev/plugins", "only the dev/plugins checkout may seal a trial")
    require(git("rev-parse", "HEAD") == sha, "candidate commit mismatch")
    command("git", "-C", checkout, "diff", "--quiet", "HEAD", "--")


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def regular(path, maximum):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= maximum, "invalid or oversized input file")


def check_badging(badging, expected_version):
    version, code = expected_identity()
    require(expected_version == version, "candidate version differs from baseline")
    packages = [x for x in badging.splitlines() if x.startswith("package:")]
    natives = [x.strip() for x in badging.splitlines() if x.startswith("native-code:")]
    require(len(packages) == len(natives) == 1, "APK must have exactly one package and ABI declaration")
    match = re.match(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'(?: |$)", packages[0])
    require(match and match.groups() == (BASE["package"], str(code), version),
            "APK package name, version name or version code mismatch")
    require(natives == ["native-code: 'arm64-v8a'"], "only the arm64-v8a APK is permitted")


def check_unsigned_zip(path):
    regular(path, MAX_APK)
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and names.count("AndroidManifest.xml") == 1, "ambiguous APK entries")
        # Refuse JAR signatures even if invalid rather than overwriting a signed APK.
        require(not any(re.fullmatch(r"META-INF/[^/]+[.](SF|RSA|DSA|EC)", name, re.I) for name in names),
                "input contains an existing JAR signature")
        # The v2/v3 APK signing block sits immediately before the ZIP central directory.
        # zipfile provides the parsed central-directory offset for this validated archive.
        if archive.start_dir >= 16:
            with path.open("rb") as stream:
                stream.seek(archive.start_dir - 16)
                require(stream.read(16) != b"APK Sig Block 42", "input contains an existing APK signing block")


def parse_signer(report):
    counts = re.findall(r"^Number of signers:\s*(\d+)\s*$", report, re.M)
    signers = re.findall(r"^Signer #(\d+) certificate SHA-256 digest:\s*([0-9a-fA-F]{64})\s*$", report, re.M)
    require(counts == ["1"] and len(signers) == 1 and signers[0][0] == "1", "exactly one valid signer required")
    require(re.search(r"^Verified using v[23](?:[.]1)? scheme .*:\s*true\s*$", report, re.M),
            "APK must have a verified v2/v3 signature")
    fingerprint = signers[0][1].lower()
    require(fingerprint != BASE["signer"].lower(), "the official release signing identity is forbidden in trial packaging")
    return fingerprint


def sdk_tool(build_tools, name):
    candidate = Path(build_tools) / name
    if os.name == "nt":
        candidate = candidate.with_suffix(".bat" if name == "apksigner" else ".exe")
    require(candidate.is_file(), "required SDK build tool is missing: " + name)
    return candidate


def verify_apk(apk, build_tools, expected_version):
    check_badging(command(sdk_tool(build_tools, "aapt"), "dump", "badging", apk).decode("utf-8"), expected_version)
    command(sdk_tool(build_tools, "zipalign"), "-c", "-P", "16", "4", apk)
    report = command(sdk_tool(build_tools, "apksigner"), "verify", "--verbose", "--print-certs", apk)
    return parse_signer(report.decode("utf-8"))


def exclusive_copy(source, output):
    # All expensive work completes before this exclusive creation; failed writes leave no artifact.
    with source.open("rb") as src, output.open("xb") as dst:
        try:
            shutil.copyfileobj(src, dst, 1024 * 1024)
            dst.flush()
            os.fsync(dst.fileno())
        except BaseException:
            dst.close()
            output.unlink(missing_ok=True)
            raise


def seal(unsigned: Path, output: Path, recipient: str, build_tools: Path, expected_sha: str,
         expected_version: str, *, checkout: Path = ROOT):
    """Generate a throwaway test signer and write only recipient-encrypted ZIP output."""
    unsigned, output, build_tools, checkout = map(Path, (unsigned, output, build_tools, checkout))
    require(output.name.endswith(".zip.age") and output.parent.is_dir(), "output must be a new .zip.age in an existing directory")
    require(not output.exists() and not output.is_symlink(), "output already exists")
    validate_recipient(recipient)
    check_checkout(checkout, expected_sha)
    version, code = expected_identity()
    require(expected_version == version, "candidate version differs from baseline")
    regular(unsigned, MAX_APK)
    # age itself checks the public key's checksum before generating a signer.
    command("age", "--encrypt", "-r", recipient, data=b"")
    with tempfile.TemporaryDirectory(prefix="rikka-trial-") as tmp:
        work = Path(tmp)
        original, aligned, apk = work / "unsigned.apk", work / "aligned.apk", work / "trial.apk"
        key, bundle, encrypted = work / "ephemeral.p12", work / "trial.zip", work / "trial.zip.age"
        shutil.copyfile(unsigned, original)
        check_unsigned_zip(original)
        check_badging(command(sdk_tool(build_tools, "aapt"), "dump", "badging", original).decode("utf-8"), expected_version)
        command(sdk_tool(build_tools, "zipalign"), "-P", "16", "4", original, aligned)
        # A new non-release certificate, no existing key or password is accepted by this path.
        password_env = {"RIKKA_EPHEMERAL_PASS": secrets.token_hex(32)}
        command("keytool", "-genkeypair", "-alias", "trial", "-keystore", key, "-storetype", "PKCS12",
                "-storepass:env", "RIKKA_EPHEMERAL_PASS", "-keypass:env", "RIKKA_EPHEMERAL_PASS",
                "-dname", "CN=RikkaHub Mod Temporary Trial", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-noprompt", env=password_env)
        certificate = command("keytool", "-exportcert", "-alias", "trial", "-keystore", key,
                              "-storetype", "PKCS12", "-storepass:env", "RIKKA_EPHEMERAL_PASS", env=password_env)
        expected_signer = hashlib.sha256(certificate).hexdigest()
        require(expected_signer != BASE["signer"].lower(), "test certificate must not equal the release signer")
        command(sdk_tool(build_tools, "apksigner"), "sign", "--ks", key, "--ks-type", "PKCS12",
                "--ks-key-alias", "trial", "--ks-pass", "env:RIKKA_EPHEMERAL_PASS",
                "--key-pass", "env:RIKKA_EPHEMERAL_PASS", "--v4-signing-enabled", "false",
                "--out", apk, aligned, env=password_env)
        signer = verify_apk(apk, build_tools, expected_version)
        require(signer == expected_signer, "APK signer is not the generated test certificate")
        regular(apk, MAX_APK)
        record = {"schema": 1, "purpose": PURPOSE, "candidate_sha": expected_sha,
                  "package": BASE["package"], "version_name": version, "version_code": code,
                  "abi": "arm64-v8a", "apk_sha256": digest(apk), "signer_sha256": signer}
        with zipfile.ZipFile(bundle, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.write(apk, "trial.apk")
            archive.writestr("trial.json", json.dumps(record, sort_keys=True) + "\n")
        command("age", "--encrypt", "-r", recipient, "-o", encrypted, bundle)
        regular(encrypted, MAX_ENVELOPE)
        with encrypted.open("rb") as stream:
            require(stream.readline(64) == b"age-encryption.org/v1\n", "unexpected encrypted envelope format")
        receipt = {**record, "envelope_sha256": digest(encrypted)}
        exclusive_copy(encrypted, output)
        return receipt


def inspect(sealed: Path, identity: Path, output: Path, build_tools: Path, expected_sha: str,
            expected_version: str, expected_envelope_sha256: str):
    """On the recipient's trusted machine, decrypt and verify before exposing the APK."""
    sealed, identity, output, build_tools = map(Path, (sealed, identity, output, build_tools))
    require(output.parent.is_dir() and not output.exists() and not output.is_symlink(), "output must be a new directory")
    validate_sha(expected_sha)
    validate_digest(expected_envelope_sha256)
    version, code = expected_identity()
    require(expected_version == version, "candidate version differs from baseline")
    regular(sealed, MAX_ENVELOPE)
    with tempfile.TemporaryDirectory(prefix="rikka-trial-open-") as tmp:
        work = Path(tmp)
        copied, bundle, apk = work / "input.age", work / "trial.zip", work / "trial.apk"
        shutil.copyfile(sealed, copied)
        require(digest(copied) == expected_envelope_sha256, "ciphertext SHA-256 mismatch")
        command("age", "--decrypt", "-i", identity, "-o", bundle, copied)
        regular(bundle, MAX_ENVELOPE)
        with zipfile.ZipFile(bundle) as archive:
            require(sorted(archive.namelist()) == ["trial.apk", "trial.json"], "unexpected trial package entries")
            meta, package = archive.getinfo("trial.json"), archive.getinfo("trial.apk")
            require(meta.file_size <= 8192 and 0 < package.file_size <= MAX_APK
                    and meta.compress_type == package.compress_type == zipfile.ZIP_STORED,
                    "invalid trial package sizes or compression")
            record = json.loads(archive.read(meta).decode("utf-8"))
            require(isinstance(record, dict) and record.keys() == META_KEYS, "invalid trial record")
            require(type(record["schema"]) is int and record["schema"] == 1 and record["purpose"] == PURPOSE
                    and record["candidate_sha"] == expected_sha and record["package"] == BASE["package"]
                    and record["version_name"] == version and type(record["version_code"]) is int
                    and record["version_code"] == code and record["abi"] == "arm64-v8a", "trial receipt identity mismatch")
            validate_digest(record["apk_sha256"])
            validate_digest(record["signer_sha256"])
            with archive.open(package) as src, apk.open("xb") as dst:
                shutil.copyfileobj(src, dst, 1024 * 1024)
        require(digest(apk) == record["apk_sha256"], "APK SHA-256 mismatch")
        require(verify_apk(apk, build_tools, expected_version) == record["signer_sha256"], "APK certificate mismatch")
        # Never create a recipient output directory until every check has passed.
        output.mkdir(mode=0o700)
        try:
            exclusive_copy(apk, output / "trial.apk")
            with (output / "trial.json").open("x", encoding="utf-8") as stream:
                json.dump(record, stream, sort_keys=True);stream.write("\n")
        except BaseException:
            for name in ("trial.apk", "trial.json"):
                (output / name).unlink(missing_ok=True)
            output.rmdir()
            raise
        return {**record, "envelope_sha256": expected_envelope_sha256}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    pack = commands.add_parser("seal", help="seal using a fresh ephemeral certificate, not an upgrade signer")
    pack.add_argument("--unsigned", type=Path, required=True)
    pack.add_argument("--recipient", required=True)
    read = commands.add_parser("inspect", help="decrypt and verify on the recipient's own machine")
    read.add_argument("--sealed", type=Path, required=True)
    read.add_argument("--identity", type=Path, required=True)
    read.add_argument("--expected-envelope-sha256", required=True)
    for command_parser in (pack, read):
        command_parser.add_argument("--output", type=Path, required=True)
        command_parser.add_argument("--build-tools", type=Path, required=True)
        command_parser.add_argument("--expected-sha", required=True)
        command_parser.add_argument("--expected-version", required=True)
    args = vars(parser.parse_args())
    operation = args.pop("operation")
    try:
        print(json.dumps((seal if operation == "seal" else inspect)(**args), sort_keys=True))
    except (ValueError, OSError, zipfile.BadZipFile) as exc:
        parser.exit(1, "trial packaging rejected: " + str(exc) + "\n")


if __name__ == "__main__":
    main()
