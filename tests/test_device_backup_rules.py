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
            root=Path(tmp);self.candidate(root);verify(root)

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
