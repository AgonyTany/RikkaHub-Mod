package me.rerere.mod

import kotlinx.serialization.json.*
import me.rerere.mod.runtime.*
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkspaceRouteTest {
    private val scope=CallScope("assistant","chat","primary")
    private val route=WorkspaceRoute("primary","server#12345678","/home/ubuntu",true)
    private fun path(value:String)=buildJsonObject { put("path",value) }
    @Test fun relativeAndAbsolute() {
        val bound=route.bind(scope,Port.FILE_READ,path("a/b"))
        assertEquals("/home/ubuntu/a/b",bound.getValue("path").jsonPrimitive.content)
        assertEquals(route.label,bound.getValue("workspace").jsonPrimitive.content)
        assertEquals(bound,route.bind(scope,Port.FILE_READ,path("/home/ubuntu/a/b")))
        val local=WorkspaceRoute("primary","phone#12345678","/workspace",false)
        assertEquals("/workspace/report.txt",local.bind(scope,Port.FILE_WRITE,path("report.txt")).getValue("path").jsonPrimitive.content)
    }
    @Test fun noFallback() {
        for (p in listOf("/home/ubuntu2/test","../escape","x/../../file","a\\..\\x","/etc/passwd")) {
            assertThrows(IllegalArgumentException::class.java) { route.bind(scope,Port.FILE_READ,path(p)) }
        }
        assertThrows(IllegalArgumentException::class.java) { route.bind(scope.copy(workspace="other"),Port.FILE_READ,path("a")) }
        assertThrows(IllegalArgumentException::class.java) { route.bind(scope,Port.FILE_READ,buildJsonObject {put("workspace","other");put("path","a")}) }
        assertThrows(IllegalArgumentException::class.java) { route.bind(scope,Port.TERMINAL,buildJsonObject {put("command","pwd");put("run_in_background",true)}) }
    }
    @Test fun realAdapterAndNoBoundTarget() = runBlocking {
        val native=listOf(Tool(name="workspace_read_file",description="fixture",execute={
            val args=it.jsonObject
            assertEquals(route.label,args.getValue("workspace").jsonPrimitive.content)
            listOf(UIMessagePart.Text(args.getValue("path").jsonPrimitive.content))
        }))
        assertFalse(ChatExtensions.nativePorts(native).containsKey(Port.FILE_READ))
        val port=ChatExtensions.nativePorts(native,route).getValue(Port.FILE_READ)
        val req=NativeCall(Identity("fixture","a".repeat(64)),scope,"""{"name":"workspace_read_file","args":{"path":"result.txt"}}""") { true }
        assertEquals("\"/home/ubuntu/result.txt\"",port.call(req))
    }
}
