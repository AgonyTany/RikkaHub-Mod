package me.rerere.mod.runtime

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import me.rerere.mod.plugins.*
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A caller may approve only one invocation. No prompt handler means deny. */
fun interface Approval { suspend fun ask(subject: Identity, access: Access): Boolean }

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
        @Volatile var failures = 0
    }
    private val live = ConcurrentHashMap<String,Session>()
    private val slot = Mutex()
    @Volatile private var onTrip: ((Registration,Identity,Fault)->Unit)? = null
    fun observeTrips(listener:(Registration,Identity,Fault)->Unit) { onTrip=listener }

    /** Digest covers both the exact declaration and the code. Installed packages must also verify their origin. */
    fun install(manifestJson: String, scripts: Map<String,String>, assets:Map<String,String> = emptyMap()): Identity {
        val spec = PluginManifest.parse(manifestJson)
        val entries = scripts.toSortedMap()
        require(entries.isNotEmpty() && entries.keys == spec.contributions.map { it.key }.toSet())
        require(entries.values.all { it.isNotBlank() && it.length <= MAX_SOURCE })
        require(Access.RUN.key in spec.permissions && spec.permissions.all { key -> Access.entries.any { it.key == key } })
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(s: String) {
            val bytes = s.toByteArray()
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); digest.update(bytes)
        }
        add(manifestJson);entries.forEach { (k,v) -> add(k);add(v) }
        if(assets.isNotEmpty()) {
            add("/workspace-assets/v1")
            assets.toSortedMap().forEach { (k,v) -> add(k);add(v) }
        }
        val who = Identity(spec.id, digest.digest().joinToString("") { "%02x".format(it) })
        registry.install(spec) {
            object : Plugin {
                override fun start(context: PluginContext) {
                    val session = Session(spec, who, entries)
                    context.onDispose { live.remove(spec.id,session);session.scope.cancel() }
                    check(live.putIfAbsent(spec.id,session) == null)
                    entries.keys.forEach { context.register(it,session) }
                }
            }
        }
        return who
    }

    internal fun identity(entry: Registration): Identity? = live[entry.owner]?.takeIf { registry.owns(entry,it) }?.who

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
