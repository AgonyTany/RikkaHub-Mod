"""The public SDK permission table must distinguish ordinary local and server-backed skills."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / 'modules/plugin-runtime/src/main/java/me/rerere/mod/runtime'


class NativeSkillDocsTest(unittest.TestCase):
    def test_sdk_skill_permissions_match_local_and_server_metadata(self):
        # The existing production declaration is authoritative; this is a docs
        # consistency check, not an attempt to execute or authorize a delegate.
        bridge = (RUNTIME / 'NativeBridge.kt').read_text(encoding='utf-8')
        metadata = (RUNTIME / 'NativeSkillMetadata.kt').read_text(encoding='utf-8')
        self.assertIn('SKILL(Access.TOOLS)', bridge)
        self.assertIn('mutableSetOf(Access.RUN,port.access)', bridge)
        self.assertRegex(bridge, r'if \(port == Port\.SKILL\) \{\s+val arguments = [^\n]+\s+if \(arguments != null && NativeSkillMetadata\.server\(arguments\) != null\) \{\s+required\.add\(Access\.NETWORK\)')
        self.assertIn('SERVER_ARGUMENT = "server"', metadata)
        self.assertIn('takeIf(String::isNotBlank)', metadata)
        doc = (ROOT / 'docs/sdk.md').read_text(encoding='utf-8')
        rows = re.findall(r'^\| SKILL \|([^|]+)\|([^|]+)\|$', doc, re.M)
        self.assertEqual(len(rows), 1)
        tool, permissions = rows[0]
        self.assertIn('use_skill', tool)
        self.assertIn('args.server', tool)
        cases = re.fullmatch(r'\s*本地：([^；]+)；服务器：([^|]+?)\s*', permissions)
        self.assertIsNotNone(cases, 'document the two SKILL origin permission sets')
        self.assertEqual({p.strip() for p in cases[1].split(',')}, {'tools.invoke'})
        self.assertEqual({p.strip() for p in cases[2].split(',')}, {'tools.invoke', 'network'})
        self.assertRegex(doc, r'非空白[^\n]*`args\.server`[^\n]*`network`')
