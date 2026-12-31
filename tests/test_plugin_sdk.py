"""Contract tests for the offline native plugin authoring tools."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from plugin_sdk import new, pack


class PluginSdkTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name)
        self.source = self.base / "source"
        self.output = self.base / "package.zip"
        new(self.source, "sample.echo", "示例 Echo")

    def update(self, **changes):
        path = self.source / "plugin.json"
        manifest = json.loads(path.read_text(encoding="utf-8"))
        manifest.update(changes)
        path.write_text(json.dumps(manifest, ensure_ascii=False), encoding="utf-8")

    def reject(self):
        with self.assertRaises(ValueError):
            pack(self.source, self.output)
        self.assertFalse(self.output.exists(), "failed validation produced an archive")

    def test_cli_template_and_deterministic_pack(self):
        directory = self.base / "cli-created"
        other = self.base / "second.zip"
        subprocess.run([sys.executable, str(ROOT / "tools/plugin_sdk.py"),
                        "new", str(directory), "--id", "demo.echo", "--name", "中文 Echo"], check=True)
        subprocess.run([sys.executable, str(ROOT / "tools/plugin_sdk.py"),
                        "pack", str(directory), str(self.output)], check=True)
        # Changing mtimes must not change the bundle.
        for path in directory.rglob("*"):
            os.utime(path, (1700000000, 1700000000))
        pack(directory, other)
        self.assertEqual(self.output.read_bytes(), other.read_bytes())
        with zipfile.ZipFile(other) as archive:
            self.assertIsNone(archive.testzip())
            self.assertEqual(archive.namelist(), ["plugin.json", "scripts/echo.js"])
            self.assertEqual(archive.comment, b"")
            manifest = json.loads(archive.read("plugin.json"))
            self.assertEqual(manifest["id"], "demo.echo")
            self.assertEqual(manifest["name"], "中文 Echo")
            self.assertEqual(manifest["version"], "1.0.0")
            self.assertEqual(manifest["api"], 1)
            self.assertEqual(manifest["permissions"], ["script.run", "chat.current"])
            self.assertEqual(archive.read("scripts/echo.js"), (ROOT / "sdk/templates/basic-tool/scripts/echo.js").read_bytes())

    def test_no_overwriting(self):
        before = (self.source / "plugin.json").read_bytes()
        with self.assertRaises((ValueError, FileExistsError)):
            new(self.source, "other.id", "Other")
        self.assertEqual(before, (self.source / "plugin.json").read_bytes())
        self.output.write_bytes(b"keep")
        with self.assertRaises((ValueError, FileExistsError)):
            pack(self.source, self.output)
        self.assertEqual(self.output.read_bytes(), b"keep")
        with self.assertRaises(ValueError):
            pack(self.source, self.source / "extra.zip")

    def test_reserved_and_invalid_manifest(self):
        baseline = (self.source / "plugin.json").read_bytes()
        for invalid in [
            {"id": "host.test"}, {"id": "compat.claude.test"}, {"id": "../test"}, {"id": "Bad"},
            {"api": True}, {"version": "01.0.0"}, {"version": "1.0"}, {"version": "1.2.3-pre"},
            {"version": "1000000000.0.0"}, {"unknown": "not supported"},
            {"permissions": ["script.run", "unknown"]}, {"permissions": []},
            {"permissions": ["script.run", "script.run"]}, {"name": "bad\u0000name"}, {"name": "bad\ue000name"}, {"name": "bad\uf8ffname"},
            {"category": "TOOL", "contributions": []},
            {"dependencies": {"sample.echo": "1.0.0"}}, {"dependencies": {"host.test": "1.0.0"}},
            {"dependencies": {"bad": "1.0"}},
            {"contributions": [{"kind": "CHAT_TOOL", "key": "echo"}]},
            {"contributions": [{"kind": "CHAT_TOOL", "key": "echo", "invocation": "WRONG"}]},
            {"contributions": [{"kind": "CHAT_TOOL", "key": "echo", "invocation": "DIRECT", "priority": 1001}]},
            {"contributions": [{"kind": "COMMAND", "key": "echo", "invocation": "LOAD"}]},
            {"contributions": [{"kind": "HOOK", "key": "echo"}]},
            {"contributions": [{"kind": "UI", "key": "echo", "slot": "WRONG"}]},
            {"contributions": [{"kind": "COMMAND", "key": "echo", "slot": "INPUT"}]},
            {"contributions": [{"kind": "COMMAND", "key": "echo"}, {"kind": "COMMAND", "key": "echo"}]},
            {"icon": "../outside.png"}, {"icon": "picture.jpg"},
        ]:
            with self.subTest(invalid=invalid):
                self.update(**invalid)
                self.reject()
                (self.source / "plugin.json").write_bytes(baseline)

    def test_duplicate_manifest_keys_and_utf8(self):
        path = self.source / "plugin.json"
        baseline = path.read_bytes()
        path.write_bytes(b'{"api":1,' + baseline.lstrip()[1:])
        self.reject()
        path.write_bytes(baseline)
        script = self.source / "scripts/echo.js"
        script.write_bytes(b"\xff")
        self.reject()
        script.write_text("   \n", encoding="utf-8")
        self.reject()

    def test_unlisted_missing_and_unsafe_paths(self):
        script = self.source / "scripts/echo.js"
        previous = script.read_bytes()
        script.unlink()
        self.reject()
        script.write_bytes(previous)
        extra = self.source / "scripts/extra.js"
        extra.write_text("() => 0", encoding="utf-8")
        self.reject()
        extra.unlink()
        workspace = self.source / "workspace"
        workspace.mkdir()
        (workspace / "nested").mkdir()
        (workspace / "nested" / "data.txt").write_text("nested is unsupported", encoding="utf-8")
        self.reject()

    @unittest.skipUnless(hasattr(os, "symlink"), "symlink test unavailable")
    def test_symlinks_and_special_files(self):
        outside = self.base / "outside"
        outside.write_bytes(b"not to be copied")
        link = self.source / "README.md"
        link.symlink_to(outside)
        self.reject()
        link.unlink()
        if hasattr(os, "mkfifo"):
            os.mkfifo(link)
            self.reject()
            link.unlink()
        self.output.symlink_to(outside)
        with self.assertRaises((ValueError, FileExistsError)):
            pack(self.source, self.output)
        self.assertEqual(outside.read_bytes(), b"not to be copied")

    def test_size_and_entry_limits(self):
        script = self.source / "scripts/echo.js"
        baseline = script.read_bytes()
        script.write_bytes(b"x" * (96 * 1024 + 1))
        self.reject()
        script.write_bytes(baseline)
        workspace = self.source / "workspace"
        workspace.mkdir()
        for n in range(44):
            (workspace / f"file{n}.txt").write_bytes(b"x" * (96 * 1024))
        self.reject()  # total uncompressed bytes > 4 MiB
        for path in workspace.iterdir():
            path.unlink()
        for n in range(159):
            (workspace / f"file{n}.txt").write_bytes(b"")
        self.reject()  # total files > 160

    def test_valid_icon_workspace_and_source_only_docs(self):
        self.update(icon="icons/logo.png")
        (self.source / "icons").mkdir()
        # The native reader only requires bounded PNG path/payload.
        icon = b"\x89PNG\r\n\x1a\n"
        (self.source / "icons/logo.png").write_bytes(icon)
        (self.source / "workspace").mkdir()
        (self.source / "workspace/note.txt").write_text("示例资料", encoding="utf-8")
        (self.source / "README.md").write_text("Source documentation", encoding="utf-8")
        pack(self.source, self.output)
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(archive.namelist(), ["icons/logo.png", "plugin.json", "scripts/echo.js", "workspace/note.txt"])
            self.assertEqual(archive.read("icons/logo.png"), icon)
            self.assertEqual(archive.read("workspace/note.txt").decode("utf-8"), "示例资料")

    def test_pack_does_not_execute_scripts(self):
        script = self.source / "scripts/echo.js"
        # A throw-on-evaluation expression can be packaged, not executed.
        # The SDK is a format packer, not a JavaScript runtime.
        code = b"(() => { throw new Error('not to execute'); })()"
        script.write_bytes(code)
        pack(self.source, self.output)
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(archive.read("scripts/echo.js"), code)


if __name__ == "__main__":
    unittest.main()
