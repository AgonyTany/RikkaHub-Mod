"""Ordinary synthetic source fixtures for the lifecycle extractor's owner boundary."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO=Path(__file__).resolve().parents[1]
EXTRACT=REPO/'tools/regression-fixtures/extract_lifecycle.py'
ACCOUNT='app/src/main/java/me/rerere/rikkahub/data/ai/account/ProviderAccountManager.kt'

class LifecycleExtractionTest(unittest.TestCase):
    def run_fixture(self,root,successor,terminator=True):
        source=root/'source';out=root/'out'
        def write(path,text):
            target=source/path;target.parent.mkdir(parents=True,exist_ok=True);target.write_text(text)
        for path in ('common/src/main/java/me/rerere/common/http/Request.kt',
                     'oauth/src/main/java/me/rerere/oauth/OAuthHttpClient.kt',
                     'app/src/main/java/me/rerere/rikkahub/data/ai/mcp/McpOAuthDiscoveryClient.kt'):
            write(path,'// ordinary synthetic source\n')
        for name in ('DeepSeek','MiMo','Step'):
            indent='                    ' if name=='Step' else '            '
            body=indent+'httpClient.newCall(request).awaitConsumed {\n'+indent+'    "ordinary ASR fixture"\n'+indent+'}\n'
            if name=='Step':body+='    private fun parseSseTranscript() = "fixture"\n    private fun publishTranscript() = Unit\n'
            write('speech/src/main/java/me/rerere/asr/providers/'+name+'ASRController.kt',body)
        write('ai/src/main/java/me/rerere/ai/provider/providers/claude/ClaudeProvider.kt',
              '            val bodyStr = client.newCall(request).awaitConsumed { "fixture" }\n            val bodyJson = bodyStr\n')
        write(ACCOUNT,'''class FixtureAccountOwner {
    private suspend fun fetchChatGPTJwks(): JsonObject {
        return client.newCall(request).awaitConsumed { response ->
            ordinaryJwksResult(response)
        }
    }
    // 登录由 fixture
    private suspend fun fetchGrokEmail(credential: OAuthCredential): String? = runCatching {
        client.newCall(request).awaitConsumed { response ->
            if (!response.isSuccessful) return@awaitConsumed null
            ordinaryEmailResult(response)
        }
    }.onFailure {
        ordinaryFailure(it)
''' + ('    }.getOrNull()\n' if terminator else '') + f'''
    private suspend fun {successor}() {{
        client.newCall(request).awaitConsumed {{ response ->
            unrelatedSiblingResult(response)
        }}
    }}
}}
''')
        write('app/src/main/java/me/rerere/rikkahub/data/ai/mcp/McpOAuthCoordinator.kt',
              '    suspend fun ensureFreshToken() = Unit\n    suspend fun needsAuthorization() = Unit\n'
              '    private suspend fun persistOAuthState() = Unit\n    private fun computeExpiry() = Unit\n')
        result=subprocess.run([sys.executable,str(EXTRACT),str(source),str(out)],
                              capture_output=True,text=True)
        return result,out

    def test_account_consumer_is_bounded_by_its_own_body_not_adjacent_method_name(self):
        for successor in ('replaceCredential','anotherOrdinaryMember'):
            with self.subTest(successor=successor),tempfile.TemporaryDirectory() as directory:
                result,out=self.run_fixture(Path(directory),successor)
                self.assertEqual(result.returncode,0,result.stderr)
                generated=(out/'ConsumerSlices.kt').read_text()
                self.assertIn('suspend fun jwks(call:Call):JsonObject =\n        call.awaitConsumed { response ->\n            ordinaryJwksResult(response)\n        }',generated)
                self.assertIn('suspend fun userinfo(call:Call):String? =\n        call.awaitConsumed { response ->\n            if (!response.isSuccessful) return@awaitConsumed null\n            ordinaryEmailResult(response)\n        }',generated)
                self.assertNotIn('unrelatedSiblingResult',generated)

    def test_missing_own_body_end_cannot_be_satisfied_by_next_member(self):
        with tempfile.TemporaryDirectory() as directory:
            result,out=self.run_fixture(Path(directory),'updateAccount',terminator=False)
            self.assertNotEqual(result.returncode,0,'unterminated account body was accepted')
            self.assertIn('fetchGrokEmail',result.stderr)
            self.assertFalse((out/'ConsumerSlices.kt').exists())
