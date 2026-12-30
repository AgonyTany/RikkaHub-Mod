package me.rerere.mod

import kotlinx.serialization.json.*
import me.rerere.mod.runtime.*

/** Resolve only the host-selected primary, never the first available fallback. */
data class WorkspaceRoute(val id:String,val label:String,val directory:String,val remote:Boolean, val resources:ResourceSync?=null, val current:suspend ()->Boolean = { true }) {
    init { require(id.isNotBlank() && label.isNotBlank() && directory.startsWith('/')) }
    fun bind(scope:CallScope,port:Port,input:JsonObject):JsonObject {
        require(scope.workspace==id)
        require(input["workspace"]?.jsonPrimitive?.content?.let { it==label } != false)
        val out=input.toMutableMap()
        out["workspace"]=JsonPrimitive(label)
        if(port==Port.TERMINAL) {
            require(input.keys.all { it in setOf("workspace","command","timeout") })
            val cmd=input.getValue("command").jsonPrimitive
            require(cmd.isString && cmd.content.isNotBlank() && cmd.content.length<=4096 && '\u0000' !in cmd.content)
            out["timeout"]=JsonPrimitive((input["timeout"]?.jsonPrimitive?.int ?: 10).coerceIn(1,10))
        } else {
            require(port==Port.FILE_READ || port==Port.FILE_WRITE)
            val root=directory.trimEnd('/')
            require(input.getValue("path").jsonPrimitive.isString)
            if(port==Port.FILE_WRITE && "text" in input) {
                val overwrite=input["overwrite"]?.jsonPrimitive?.boolean ?: false
                out["overwrite"]=JsonPrimitive(overwrite)
            }
            val path=input.getValue("path").jsonPrimitive.content.replace('\\','/')
            require(path.isNotBlank() && path==path.trim() && path.none { it.isISOControl() })
            val relative=if(path.startsWith('/')) {require(path.startsWith("$root/"));path.removePrefix("$root/")} else path
            require(relative.split('/').all { it.isNotEmpty() && it!="." && it!=".." })
            out["path"]=JsonPrimitive("$root/$relative")
        }
        return JsonObject(out)
    }
}
