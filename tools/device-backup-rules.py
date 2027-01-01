"""Verify the actual assembled Android backup resources, preserving non-plugin defaults."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
PRIVATE = {
    ("file", "plugins/"),
    ("file", "plugin-permissions-v1.json"),
    ("file", "plugin-permissions-v1.json.bak"),
    ("file", "plugin-permissions-v1.json.new"),
    ("sharedpref", "crash_handler.xml"),
}


def verify(root):
    app = Path(root) / "app/src/main"
    application = ET.parse(app / "AndroidManifest.xml").getroot().find("application")
    if application is None or any(application.get(ANDROID+key) != value for key,value in {
        "allowBackup":"true", "fullBackupContent":"@xml/backup_rules",
        "dataExtractionRules":"@xml/data_extraction_rules",
    }.items()):
        raise ValueError("Unexpected Android backup manifest")
    legacy = ET.parse(app / "res/xml/backup_rules.xml").getroot()
    modern = ET.parse(app / "res/xml/data_extraction_rules.xml").getroot()
    if legacy.tag != "full-backup-content" or modern.tag != "data-extraction-rules":
        raise ValueError("Unexpected backup resource root")

    def rules(node, kind):
        return {(child.get("domain"),child.get("path")) for child in node.findall(kind)}

    # Android's explicit include list replaces the default scope. The single
    # upload/ directory excludes all device-local plugin and crash state already;
    # exclusions outside this allowlist are fatal FullBackupContent lint errors.
    # Keep exactly the original include (not a wider path or altered flags).
    if (legacy.attrib or len(legacy) != 1 or legacy[0].tag != "include"
            or legacy[0].attrib != {"domain":"file", "path":"upload/"}
            or len(legacy[0])):
        raise ValueError("Legacy backup must retain the exact upload-only allowlist")
    if any(domain == "file" and path.startswith("upload/") for domain,path in PRIVATE):
        raise ValueError("Device-local state must remain outside the legacy upload-only scope")
    for name in ("cloud-backup","device-transfer"):
        children=modern.findall(name)
        if len(children) != 1 or rules(children[0],"include") or not PRIVATE <= rules(children[0],"exclude"):
            raise ValueError(f"Backup exclusions/default scope invalid: {name}")
    print("Android system backup rules: legacy upload-only, cloud and D2D exclude local plugin state and crash preference")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
