package me.rerere.mod.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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
            if (!runtime.allowed(entry,required,approval)) return failure(Fault.DENIED)
            if (runtime.identity(entry) != caller || runtime.permissions.revision() != rev) return failure(Fault.INACTIVE)
            val limit=if(port in setOf(Port.TERMINAL,Port.FILE_WRITE,Port.FILE_READ)) 75000L else 15000L
            val value = withTimeoutOrNull(limit) { adapter.call(NativeCall(caller,scope,body) {
                runtime.identity(entry)==caller && runtime.permissions.revision()==rev
            }) }
                ?: return failure(Fault.TIMEOUT)
            if (runtime.identity(entry) != caller || runtime.permissions.revision() != rev) return failure(Fault.INACTIVE)
            if (value.length > MAX_OUTPUT) failure(Fault.TOO_LARGE) else Outcome.Success(value)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure(Fault.WORKER) }
        finally { executing.remove(key) }
    }
}
