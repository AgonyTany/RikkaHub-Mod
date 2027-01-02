package me.rerere.mod.runtime

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext

/** Narrow, typed ports. A script never supplies its identity, workspace or approval callback. */
enum class Port(val access: Access) {
    UI_ADD(Access.UI), UI_OVERRIDE(Access.LAYOUT), THEME(Access.LAYOUT), INPUT(Access.UI),
    CHAT(Access.CHAT), HISTORY(Access.HISTORY), MODEL(Access.MODEL), REQUEST(Access.REQUEST),
    RESPONSE(Access.RESPONSE), EVENTS(Access.HOOK), TOOL(Access.TOOLS), SKILL(Access.TOOLS),
    MCP(Access.TOOLS), SEARCH(Access.NETWORK), MEMORY(Access.MEMORY), FILE_READ(Access.FILE_READ),
    FILE_WRITE(Access.FILE_WRITE), TERMINAL(Access.SHELL), NETWORK(Access.NETWORK), STORAGE(Access.STORE),
    SETTINGS(Access.SETTINGS), SERVICE(Access.SERVICE), SCHEDULE(Access.BACKGROUND), NOTIFY(Access.NOTIFY),
    BACKUP(Access.STORE), RENDER(Access.UI), SYNC(Access.FILE_WRITE)
}


/** Capability declaration for an ordinary native route; no adapter or action is invoked here. */
internal fun requiredNativeAccess(port: Port, body: String): Set<Access> {
    val required = mutableSetOf(Access.RUN,port.access)
    if (port == Port.SYNC) required.addAll(setOf(Access.TOOLS,Access.FILE_READ))
    if (port == Port.MCP || port == Port.SEARCH) required.add(Access.NETWORK)
    if (port == Port.SEARCH) required.add(Access.TOOLS)
    if (port in setOf(Port.FILE_READ,Port.FILE_WRITE,Port.TERMINAL,Port.HISTORY,Port.MEMORY)) required.add(Access.TOOLS)
    if (port == Port.SKILL) {
        val arguments = (Json.parseToJsonElement(body) as? JsonObject)?.get("args") as? JsonObject
        if (arguments != null && NativeSkillMetadata.server(arguments) != null) {
            required.add(Access.NETWORK)
        }
    }
    return required
}

data class CallScope(val assistant: String, val conversation: String, val workspace: String?)
data class NativeCall(val caller: Identity, val scope: CallScope, val body: String, val valid:()->Boolean = {false})
fun interface NativeAdapter { suspend fun call(request: NativeCall): String }

/** The exact session and policy epoch own this operation in addition to its caller. */
internal class NativeLifetime(private val session:Job, private val policy:Job) {
    val active: Boolean get() = session.isActive && policy.isActive
    private class Ended : CancellationException("Native operation lifetime ended")

    suspend fun run(block:suspend ()->Outcome):Outcome = supervisorScope {
        val cause = Ended()
        // Keep the original caller context. Do not start until both end signals
        // are attached; neither signal is a permission or an approval.
        val task = async(start=CoroutineStart.LAZY) {
            if (active) block() else failure(Fault.INACTIVE)
        }
        val links = mutableListOf<DisposableHandle>()
        fun bind(signal:Job) = signal.invokeOnCompletion {
            // A lifecycle callback can run inside registry/library transactions.
            // Marking the signal inactive is synchronous, but adapter cancellation
            // and its cleanup must never execute inline under those locks.
            Dispatchers.Default.dispatch(EmptyCoroutineContext,Runnable { task.cancel(cause) })
        }
        try {
            links += bind(session)
            links += bind(policy)
            if (active) task.await() else failure(Fault.INACTIVE)
        } catch (e:CancellationException) {
            currentCoroutineContext().ensureActive()
            // Only this lifetime's own cancellation changes the result. Preserve
            // caller/adapter cancellations and the original timeout/worker paths.
            if (generateSequence<Throwable>(e) { it.cause }.take(16).any { it === cause })
                failure(Fault.INACTIVE) else throw e
        } finally {
            links.forEach { it.dispose() }
            withContext(NonCancellable) { task.cancelAndJoin() }
        }
    }
}

/** One bridge per host operation. Expose only explicitly bound ports to this run. */
class NativeBridge(
    private val runtime: ScriptRuntime,
    private val scope: CallScope,
    adapters: Map<Port, NativeAdapter>,
    private val approval: Approval = Approval { _,_ -> false },
) {
    private val routes = adapters.toMap()
    private val calls = AtomicLong()
    private val executing = ConcurrentHashMap.newKeySet<Pair<String,Port>>()

    suspend fun dispatch(entry: Registration, port: Port, body: String): Outcome {
        val caller = runtime.identity(entry) ?: return failure(Fault.INACTIVE)
        val adapter = routes[port] ?: return failure(Fault.DENIED)
        if (body.length > MAX_INPUT) return failure(Fault.TOO_LARGE)
        if (port in setOf(Port.SYNC,Port.TERMINAL,Port.FILE_READ,Port.FILE_WRITE) && scope.workspace.isNullOrBlank()) {
            return failure(Fault.DENIED)
        }
        val key = entry.owner to port
        if (calls.incrementAndGet() > 64 || !executing.add(key)) return failure(Fault.BUSY)
        return try {
            val rev = runtime.permissions.revision()
            val required = requiredNativeAccess(port, body)
            val lifetime = runtime.nativeLifetime(entry,caller,rev) ?: return failure(Fault.INACTIVE)
            fun current() = lifetime.active && runtime.identity(entry)==caller && runtime.permissions.revision()==rev
            val result = lifetime.run {
                if (!runtime.allowed(entry,required,approval)) return@run failure(Fault.DENIED)
                if (!current()) return@run failure(Fault.INACTIVE)
                val limit=if(port in setOf(Port.TERMINAL,Port.FILE_WRITE,Port.FILE_READ)) 75000L else 15000L
                withTimeoutOrNull(limit) {
                    if (!current()) return@withTimeoutOrNull failure(Fault.INACTIVE)
                    val value = adapter.call(NativeCall(caller,scope,body) { current() })
                    if (!current()) failure(Fault.INACTIVE)
                    else if (value.length > MAX_OUTPUT) failure(Fault.TOO_LARGE) else Outcome.Success(value)
                } ?: failure(Fault.TIMEOUT)
            }
            // A completion can race with lifecycle changes before the caller resumes.
            if (result is Outcome.Success && !current()) failure(Fault.INACTIVE) else result
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure(Fault.WORKER) }
        finally { executing.remove(key) }
    }
}
