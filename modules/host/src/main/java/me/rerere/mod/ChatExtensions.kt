package me.rerere.mod

import kotlinx.serialization.json.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.ToolApprovalTarget
import me.rerere.mod.plugins.HookPoint
import me.rerere.mod.runtime.*

/** Re-read only the existing bridge's current registration/policy receipt. */
internal fun NativeCall.requireCurrentReceipt() {
    check(valid()) { "Permission or plugin changed" }
}

/** Keep model metadata, reasoning, media and tool-call IDs out of third-party text hooks. */
object ChatExtensions {
    suspend fun transform(plan: ExtensionPlan?, messages: List<UIMessage>, point: HookPoint): List<UIMessage> {
        if (plan == null) return messages
        val role = when (point) {
            HookPoint.USER_TEXT -> MessageRole.USER
            HookPoint.ASSISTANT_TEXT -> MessageRole.ASSISTANT
            else -> return messages
        }
        val index = messages.indexOfLast { it.role == role && !it.isSynthetic }
        if (index < 0) return messages
        val item = messages[index]
        var edited = false
        val parts = item.parts.map { part ->
            if (part !is UIMessagePart.Text || part.hasProviderBoundContent()) return@map part
            val value = plan.transform(point,part.text)
            if (value == part.text) part else part.copy(text=value).also { edited = true }
        }
        if (!edited) return messages
        return messages.toMutableList().apply { this[index] = item.copy(parts=parts) }
    }

    fun appendTools(plan: ExtensionPlan?, native: List<Tool>, completed: Set<String> = emptySet(), route:WorkspaceRoute? = null): List<Tool> {
        if (plan == null) return native
        val bridge = PluginHost.bridge(plan.scope, nativePorts(native,route))
        val extra = plan.tools(native.mapTo(mutableSetOf()) { it.name }).filterNot { it.entry.id in completed }.mapNotNull { item ->
            val version = plan.approvalVersion(item.entry) ?: return@mapNotNull null
            Tool(
                name=item.wireName,
                description=item.description,
                parameters={ InputSchema.Obj(properties=buildJsonObject {
                    put("input",buildJsonObject { put("type","string") })
                },required=listOf("input")) },
                needsApproval={ true },
                approvalTarget=ToolApprovalTarget(version.identity.id,item.entry.spec.key,version.version,version.identity.digest),
                execute={ args ->
                    val field = args.jsonObject["input"] as? JsonPrimitive
                    require(field != null && field.isString) { "Expected a text input" }
                    val input = plan.transform(HookPoint.TOOL_INPUT,field.content)
                    val payload = buildJsonObject { put("input",input) }
                    val result = when (val answer = plan.run(item.entry,payload.toString())) {
                        is Outcome.Success -> {
                            val output = resolveOutput(bridge,item,answer.json)
                            plan.transform(HookPoint.TOOL_OUTPUT,output)
                        }
                        is Outcome.Failure -> error("Plugin failed: ${answer.reason}")
                    }
                    listOf(UIMessagePart.Text(result))
                }
            )
        }
        return if (extra.isEmpty()) native else native + extra
    }

    // Desk and server workspaces share the native tool pipeline. No automatic fallback.
    internal fun nativePorts(native: List<Tool>, route:WorkspaceRoute? = null): Map<Port,NativeAdapter> {
        val grouped = native.groupBy { tool ->
            when {
                tool.name == "search_web" -> Port.SEARCH
                tool.name == "use_skill" -> Port.SKILL
                tool.name.startsWith("mcp__") -> Port.MCP
                route!=null && tool.name == "workspace_read_file" -> Port.FILE_READ
                route!=null && tool.name in setOf("workspace_write_file","workspace_edit_file") -> Port.FILE_WRITE
                route!=null && tool.name == "workspace_shell" -> Port.TERMINAL
                tool.name in setOf("recent_chats","conversation_search") -> Port.HISTORY
                tool.name in setOf("memory_list","memory_read") -> Port.MEMORY
                else -> null
            }
        }
        val ports = grouped.keys.filterNotNull().associateWith { port ->
            NativeAdapter { call ->
                val payload = Json.parseToJsonElement(call.body).jsonObject
                val name = payload.getValue("name").jsonPrimitive.content
                val args = payload.getValue("args").jsonObject
                val workspace = port in setOf(Port.FILE_READ,Port.FILE_WRITE,Port.TERMINAL)
                val params = if(workspace) checkNotNull(route).bind(call.scope,port,args) else args
                val tool = grouped.getValue(port).single { it.name == name }
                if(workspace && (port!=Port.FILE_READ || tool.needsApproval(params))) {
                    val details="${route!!.label} · $name\n$params"
                    check(PluginApprovals.confirm(call.caller,port.access,details)) { "Workspace request cancelled" }
                    call.requireCurrentReceipt()
                } else check(!tool.needsApproval(params)) { "Use the original approval flow" }
                if (workspace) {
                    check(route!!.current()) { "Workspace changed or unavailable" }
                }
                // Every port shares this final current-state check, after any
                // native approval and any workspace refresh. Do not retry work
                // that was already handed to the original native implementation.
                call.requireCurrentReceipt()
                val parts = tool.execute(params)
                require(parts.all { it is UIMessagePart.Text })
                JsonPrimitive(parts.joinToString("\n") { (it as UIMessagePart.Text).text }).toString()
            }
        }.toMutableMap()
        if (route?.resources != null) ports[Port.SYNC] = NativeAdapter { call ->
            call.requireCurrentReceipt()
            require(call.scope.workspace==route.id)
            val request=Json.parseToJsonElement(call.body).jsonObject
            val files=request.getValue("files").jsonArray.map { it.jsonPrimitive.content }
            val assets=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Libraries.assets(call.caller) }
            require(files.size in 1..16 && files.all { it in assets })
            call.requireCurrentReceipt()
            check(PluginApprovals.confirm(call.caller,Access.FILE_WRITE,route.label+"\n"+files.joinToString("\n")))
            call.requireCurrentReceipt()
            val paths=route.resources.sync(call.caller,assets,files) { route.current() && call.valid() }
            JsonPrimitive(paths).toString()
        }
        return ports
    }

    // Only an explicitly selected chat tool can delegate once. Never recurse into a returned payload.
    private suspend fun resolveOutput(bridge: NativeBridge?, item: ToolDescriptor, result: String): String {
        val parsed = Json.parseToJsonElement(result)
        if (parsed is JsonPrimitive && parsed.isString) return parsed.content
        val request = (parsed as? JsonObject)?.get("nativeCall")?.jsonObject ?: return result
        val port = Port.valueOf(request.getValue("port").jsonPrimitive.content)
        val reply = checkNotNull(bridge).dispatch(item.entry,port,request.toString())
        check(reply is Outcome.Success) { "Native action not available or denied" }
        return Json.parseToJsonElement(reply.json).jsonPrimitive.content
    }
}
