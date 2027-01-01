from pathlib import Path
import re,sys,shutil
r=Path(sys.argv[1]);out=Path(sys.argv[2]);out.mkdir(parents=True,exist_ok=True)
paths=['common/src/main/java/me/rerere/common/http/Request.kt',
       'oauth/src/main/java/me/rerere/oauth/OAuthHttpClient.kt',
       'app/src/main/java/me/rerere/rikkahub/data/ai/mcp/McpOAuthDiscoveryClient.kt']
for path in paths:
    shutil.copyfile(r/path,out/Path(path).name)
src='''package me.rerere.mediagen.provider.providers
import okhttp3.Call
import me.rerere.common.http.await
import me.rerere.common.http.awaitConsumed
import kotlinx.serialization.json.*
import okio.BufferedSource
import org.json.JSONObject
import java.io.IOException
object ConsumerSlices {
    private val JsonInstant = Json { ignoreUnknownKeys=true }
    private fun JsonObject.claimString(key:String)=this[key]?.jsonPrimitive?.contentOrNull?.takeIf{it.isNotBlank()}
'''
def lines(s,start,end):
    if s.count(start)!=1:
        raise ValueError(f'Expected unique source boundary: {start}')
    i=s.index(start);j=s.index(end,i);return s[i:j]
for n in ['DeepSeek','MiMo','Step']:
 s=(r/('speech/src/main/java/me/rerere/asr/providers/'+n+'ASRController.kt')).read_text()
 indent='                    ' if n=='Step' else '            '
 b=re.search(r'(?m)^'+indent+r'httpClient\.newCall\(request\)\.(?:execute\(\)\.use|awaitConsumed) \{.*?^'+indent+r'\}',s,re.S|re.M).group()
 b=b.replace('httpClient.newCall(request)','call')
 func='mimo' if n=='MiMo' else n.lower()
 src+=f'    suspend fun {func}(call:Call):String =\n'+b+'\n'
 if n=='Step':src+=lines(s,'    private fun parseSseTranscript','    private fun publishTranscript')
s=(r/'ai/src/main/java/me/rerere/ai/provider/providers/claude/ClaudeProvider.kt').read_text()
part=lines(s,'            val response = client.newCall(request).execute()' if '            val response = client.newCall(request).execute()' in s else '            val bodyStr = client.newCall(request).awaitConsumed','            val bodyJson =').replace('client.newCall(request)','call')
src+='    suspend fun claude(call:Call):String {\n'+part+'            return bodyStr\n    }\n'
s=(r/'app/src/main/java/me/rerere/rikkahub/data/ai/account/ProviderAccountManager.kt').read_text()
def account_method(text,owner,ending,continuations=()):
    # Select the current method itself, not a comment or the next member's name.
    # These two owners have a one-line signature and class-level terminator.
    # Unexpected declaration/body formatting must fail rather than read a sibling.
    signature='    private suspend fun '+owner+'('
    rows=text.splitlines()
    matches=[i for i,row in enumerate(rows) if row.startswith(signature)]
    if len(matches)!=1:
        raise ValueError(f'Expected unique account method: {owner}')
    start=matches[0]
    for i in range(start+1,len(rows)):
        row=rows[i]
        if row==ending:
            return '\n'.join(rows[start:i+1])
        if row.strip() and not row.startswith('        ') and row not in continuations:
            break
    raise ValueError(f'Expected own account body terminator: {owner}')

for name,owner,ending,continuations,typ in [
    ('jwks','fetchChatGPTJwks','    }',(),'JsonObject'),
    ('userinfo','fetchGrokEmail','    }.getOrNull()',('    }.onFailure {',),'String?'),
]:
 b=account_method(s,owner,ending,continuations)
 matches=re.findall(r'(?m)^        (?:return )?client\.newCall\(request\)\.(?:await\(\)\.use|awaitConsumed) \{.*?^        \}',b,re.S|re.M)
 if len(matches)!=1: raise ValueError(f'Expected unique account consumer: {name}')
 block=matches[0].strip().removeprefix('return ').replace('client.newCall(request)','call')
 src+=f'    suspend fun {name}(call:Call):{typ} =\n        '+block+'\n'
src+='}\n'
(out/'ConsumerSlices.kt').write_text(src)

# Compile the actual coordinator refresh body and persistence contract using an in-memory settings adapter.
text=(r/'app/src/main/java/me/rerere/rikkahub/data/ai/mcp/McpOAuthCoordinator.kt').read_text()
body=lines(text,'    suspend fun ensureFreshToken','    suspend fun needsAuthorization')
persist=lines(text,'    private suspend fun persistOAuthState','    private fun computeExpiry')
(out/'RefreshSlice.kt').write_text("""package me.rerere.rikkahub.data.ai.mcp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.oauth.OAuthHttpClient
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
private const val TOKEN_REFRESH_LEEWAY_MS=60000L
private const val TAG="fixture"
data class McpOAuthState(val enabled:Boolean=true,val refreshToken:String?="fixture-original",val accessToken:String?=null,val expiresAt:Long=0,val tokenEndpoint:String?="https://fixture.invalid/token",val clientId:String?="fixture-client",val clientSecret:String?=null,val scope:String?=null)
data class Common(val oauth:McpOAuthState?=McpOAuthState(),val name:String="fixture")
data class McpServerConfig(val id:String="fixture",val serverUrl:String="https://fixture.invalid",val commonOptions:Common=Common()){fun clone(commonOptions:Common)=copy(commonOptions=commonOptions)}
data class Settings(val mcpServers:List<McpServerConfig>)
class Store{val settingsFlow=MutableStateFlow(Settings(listOf(McpServerConfig())));suspend fun update(transform:(Settings)->Settings){settingsFlow.value=transform(settingsFlow.value)}}
class RefreshSlice(private val oauthClient:OAuthHttpClient){
private val refreshLocks=ConcurrentHashMap<String,Mutex>()
private val settingsStore=Store()
private val appScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
fun revoke(){settingsStore.settingsFlow.value=Settings(listOf(latest.copy(commonOptions=latest.commonOptions.copy(oauth=null))))}
suspend fun awaitWorkers(){appScope.coroutineContext[Job]!!.children.toList().joinAll()}
val latest get()=settingsStore.settingsFlow.value.mcpServers.single()
private fun computeExpiry(expiresIn:Long?)=System.currentTimeMillis()+(expiresIn?:0)*1000
"""+body+persist+"}\n")
