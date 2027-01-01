"""Checks the complete replacement XML encoded in the active patch and gate controls."""
import re
from pathlib import Path
import runpy
import tempfile
import unittest
import xml.etree.ElementTree as ET

REPO=Path(__file__).resolve().parents[1]
verify=runpy.run_path(str(REPO/"tools/device-backup-rules.py"))["verify"]
PATCH=REPO/"patches/136-system-backup-isolation.patch"


class DeviceBackupRulesTest(unittest.TestCase):
    def candidate(self,root):
        app=root/"app/src/main"
        (app/"res/xml").mkdir(parents=True)
        (app/"AndroidManifest.xml").write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:allowBackup="true" android:fullBackupContent="@xml/backup_rules" android:dataExtractionRules="@xml/data_extraction_rules"/></manifest>')
        # Both patch hunks start at line 1 and replace complete short XML resources.
        for section in PATCH.read_text().split("diff --git ")[1:]:
            name=section.splitlines()[0].split()[-1].split("/")[-1]
            rows=section.splitlines()
            hunk=next(i for i,line in enumerate(rows) if line.startswith("@@ "))
            self.assertRegex(rows[hunk],r"^@@ -1,\d+ \+1,\d+ @@")
            content="\n".join(line[1:] for line in rows[hunk+1:] if line.startswith(("+"," ")))+"\n"
            (app/"res/xml"/name).write_text(content)
        return app/"res/xml/data_extraction_rules.xml"

    def test_same_protected_paths_in_cloud_and_device_modes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);p=self.candidate(root);verify(root)
            modern=ET.parse(p).getroot()
            private={("file","plugins/"),("file","plugin-permissions-v1.json"),
                     ("file","plugin-permissions-v1.json.bak"),("file","plugin-permissions-v1.json.new"),
                     ("sharedpref","crash_handler.xml")}
            for mode in ("cloud-backup","device-transfer"):
                rules=modern.find(mode)
                self.assertEqual(len(rules),len(private))
                self.assertEqual({(n.get("domain"),n.get("path")) for n in rules if n.tag=="exclude"},private)

    def test_legacy_upload_allowlist_contains_no_redundant_outside_excludes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);self.candidate(root)
            legacy=ET.parse(root/"app/src/main/res/xml/backup_rules.xml").getroot()
            # Android treats an explicit include as an allowlist; no other
            # domains or file paths are eligible, so outside excludes are invalid.
            self.assertEqual([(child.tag,child.attrib) for child in legacy],
                             [("include",{"domain":"file","path":"upload/"})])
            verify(root)

    def test_legacy_gate_requires_the_exact_ordinary_upload_allowlist(self):
        # These are only synthetic XML metadata changes, not backup executions.
        changes={
            "missing_include":lambda node:node.remove(node.find("include")),
            "additional_ordinary_folder":lambda node:ET.SubElement(node,"include",domain="file",path="notes/"),
            "duplicate_include":lambda node:ET.SubElement(node,"include",domain="file",path="upload/"),
            "changed_flags":lambda node:node.find("include").set("requireFlags","clientSideEncryption"),
            "outside_exclude":lambda node:ET.SubElement(node,"exclude",domain="file",path="notes/"),
        }
        for label,change in changes.items():
            with self.subTest(label=label),tempfile.TemporaryDirectory() as tmp:
                root=Path(tmp);self.candidate(root)
                p=root/"app/src/main/res/xml/backup_rules.xml";tree=ET.parse(p)
                change(tree.getroot());tree.write(p)
                with self.assertRaises(ValueError):verify(root)

    def test_missing_transfer_or_changed_normal_backup_scope_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);p=self.candidate(root);tree=ET.parse(p)
            node=tree.getroot().find("device-transfer")
            node.remove(node.find("exclude"));tree.write(p)
            with self.assertRaises(ValueError):verify(root)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);p=self.candidate(root);tree=ET.parse(p)
            ET.SubElement(tree.getroot().find("cloud-backup"),"include",domain="file",path="upload/")
            tree.write(p)
            with self.assertRaises(ValueError):verify(root)
