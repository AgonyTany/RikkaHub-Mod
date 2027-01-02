package me.rerere.mod.runtime

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import me.rerere.mod.plugins.*
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A caller may approve only one invocation. No prompt handler means deny. */
fun interface Approval { suspend fun ask(subject: Identity, access: Access): Boolean }

/** Transient verified-package input. A stored installation reloads it only when starting a session. */
data class ScriptSource(val manifestJson:String,val scripts:Map<String,String>,val assets:Map<String,String> = emptyMap())

class ScriptRuntime internal constructor(
    private val registry: PluginRegistry,
    val permissions: PermissionEngine,
    private val engine: Engine,
) {
    constructor(context: Context, registry: PluginRegistry) : this(
        registry, PermissionEngine(LocalPolicyStore(context.applicationContext.filesDir,context.applicationContext.noBackupFilesDir)), IsolatedEngine(context)
    )
    private class Session(val spec: PluginManifest,val who: Identity,val scripts: Map<String,String>) : Binding {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val nativeEnd = Job()
        @Volatile var failures = 0
    }
    private val live = ConcurrentHashMap<String,Session>()
    private val slot = Mutex()
    @Volatile private var onTrip: ((Registration,Identity,Fault)->Unit)? = null
    fun observeTrips(listener:(Registration,Identity,Fault)->Unit) { onTrip=listener }

    private data class VerifiedSource(val spec:PluginManifest,val who:Identity,val scripts:Map<String,String>)

    /** Digest covers both the exact declaration and the code. Installed packages must also verify their origin. */
    private fun verify(source:ScriptSource):VerifiedSource {
        val spec = PluginManifest.parse(source.manifestJson)
        val entries = source.scripts.toSortedMap()
        require(entries.isNotEmpty() && entries.keys == spec.contributions.map { it.key }.toSet())
        require(entries.values.all { it.isNotBlank() && it.length <= MAX_SOURCE })
        require(Access.RUN.key in spec.permissions && spec.permissions.all { key -> Access.entries.any { it.key == key } })
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(s: String) {
            val bytes = s.toByteArray()
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); digest.update(bytes)
        }
        add(source.manifestJson);entries.forEach { (k,v) -> add(k);add(v) }
        if(source.assets.isNotEmpty()) {
            add("/workspace-assets/v1")
            source.assets.toSortedMap().forEach { (k,v) -> add(k);add(v) }
        }
        val who = Identity(spec.id, digest.digest().joinToString("") { "%02x".format(it) })
        return VerifiedSource(spec,who,entries)
    }

    /** In-memory definitions have no backing package and retain their validated source. */
    fun install(manifestJson: String, scripts: Map<String,String>, assets:Map<String,String> = emptyMap()): Identity {
        val verified=verify(ScriptSource(manifestJson,scripts,assets))
        return register(verified.spec,verified.who) { verified.scripts }
    }

    /** Persisted definitions keep only metadata and a loader while inactive. Revalidate the exact
     * installed identity before starting, including declaration, scripts and workspace resources. */
    fun installStored(source:ScriptSource,reload:()->ScriptSource):Identity {
        val verified=verify(source)
        val expected=verified.who
        return register(verified.spec,expected) {
            val current=verify(reload())
            check(current.who==expected) { "Installed plugin content changed" }
            current.scripts
        }
    }

    private fun register(spec:PluginManifest,who:Identity,load:()->Map<String,String>):Identity {
        registry.install(spec) {
            object : Plugin {
                override fun start(context: PluginContext) {
                    val entries=load()
                    val session = Session(spec, who, entries)
                    context.onDispose {
                        live.remove(spec.id,session)
                        session.nativeEnd.cancel()
                        session.scope.cancel()
                    }
                    check(live.putIfAbsent(spec.id,session) == null)
                    entries.keys.forEach { context.register(it,session) }
                }
            }
        }
        return who
    }

    internal fun identity(entry: Registration): Identity? = live[entry.owner]?.takeIf { registry.owns(entry,it) }?.who

    internal fun nativeLifetime(entry:Registration,caller:Identity,revision:Long):NativeLifetime? {
        val session = live[entry.owner]?.takeIf { registry.owns(entry,it) && it.who==caller } ?: return null
        val policy = permissions.lifetime(revision) ?: return null
        return NativeLifetime(session.nativeEnd,policy)
    }

    /** Read the exact declaration identity of this registered contribution without executing it. */
    fun approvalVersion(entry: Registration): ApprovalVersion? =
        live[entry.owner]?.takeIf { registry.owns(entry,it) }?.let { ApprovalVersion(it.who,it.spec.version) }

    internal suspend fun allowed(entry: Registration, required: Set<Access>, approval: Approval): Boolean {
        val session = live[entry.owner] ?: return false
        if (!registry.owns(entry,session) || session.failures >= 3) return false
        val revision = permissions.revision()
        for (permission in required) {
            when (permissions.decide(session.who,session.spec,permission.key)) {
                Choice.ALLOW -> Unit
                Choice.ASK -> if (!approval.ask(session.who,permission)) return false
                else -> return false
            }
        }
        return revision == permissions.revision() && registry.owns(entry,session)
    }

    suspend fun invoke(entry: Registration, inputJson: String, timeout: Long = MAX_TIME,
                       approval: Approval = Approval { _, _ -> false }): Outcome {
        val session = live[entry.owner] ?: return failure(Fault.INACTIVE)
        if (!registry.owns(entry,session)) return failure(Fault.INACTIVE)
        if (inputJson.length > MAX_INPUT || timeout !in 1..MAX_TIME) return failure(Fault.TOO_LARGE)
        if (session.failures >= 3) return failure(Fault.SUSPENDED)
        val revision = permissions.revision()
        val required = linkedSetOf(Access.RUN)
        if (entry.spec.kind == Kind.CHAT_TOOL && entry.spec.invocation != Invocation.LOAD) required.add(Access.CHAT)
        when (entry.spec.kind) {
            Kind.UI -> required.add(Access.UI)
            Kind.HOOK -> {
                required.add(Access.HOOK)
                required.add(Access.CHAT)
                required.add(when (entry.spec.hook) {
                    HookPoint.USER_TEXT,HookPoint.TOOL_INPUT -> Access.REQUEST
                    else -> Access.RESPONSE
                })
            }
            Kind.SERVICE -> required.add(Access.SERVICE)
            Kind.PROVIDER,Kind.SEARCH,Kind.MCP -> required.add(Access.NETWORK)
            else -> Unit
        }
        if (!allowed(entry,required,approval)) return failure(Fault.DENIED)
        if (!slot.tryLock()) return failure(Fault.BUSY)
        try {
            if (!registry.owns(entry,session)) return failure(Fault.INACTIVE)
            if (session.failures >= 3) return failure(Fault.SUSPENDED)
            if (revision != permissions.revision()) return failure(Fault.DENIED)
            val work = session.scope.async {
                if (!registry.owns(entry,session) || revision != permissions.revision()) failure(Fault.INACTIVE)
                else engine.run(session.scripts.getValue(entry.spec.key),inputJson,timeout)
            }
            val result = try { work.await() }
            catch (cancel: CancellationException) {
                currentCoroutineContext().ensureActive()
                return failure(Fault.INACTIVE)
            } catch (_: Exception) { failure(Fault.WORKER) }
            finally { withContext(NonCancellable) { work.cancelAndJoin() } }
            if (!registry.owns(entry,session)) return failure(Fault.INACTIVE)
            if (revision != permissions.revision()) return failure(Fault.DENIED)
            if (result is Outcome.Success) session.failures = 0
            else if (result is Outcome.Failure && result.reason in setOf(Fault.SCRIPT,Fault.TIMEOUT,Fault.WORKER,Fault.TOO_LARGE)) {
                session.failures++
                if (session.failures==3) withContext(NonCancellable + Dispatchers.IO) {
                    onTrip?.invoke(entry,session.who,result.reason)
                }
            }
            return result
        } finally { slot.unlock() }
    }
}
