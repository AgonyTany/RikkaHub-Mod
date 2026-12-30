package me.rerere.mod

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import me.rerere.mod.runtime.*

/** Only packaged text resources. No interpolated code, dependency installation or automatic execution. */
class ResourceSync(
    private val read: suspend (String)->String,
    private val create: suspend (String,String)->Unit,
) {
    suspend fun sync(owner:Identity, resources:Map<String,String>, keys:List<String>, valid:suspend ()->Boolean):String {
        require(keys.size in 1..16 && keys.distinct().size==keys.size)
        require(owner.id.matches(Regex("[a-z][a-z0-9_.-]{0,95}")))
        val pending = keys.associateWith { key ->
            require(key.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,96}")))
            resources.getValue(key)
        }
        val paths=linkedMapOf<String,String>()
        for ((key,content) in pending) {
            val relative=".rikka-plugins/${owner.id}/${owner.digest}/$key"
            check(valid())
            val previous=try { read(relative) } catch(e:CancellationException) {throw e} catch(_:Exception) {null}
            if(previous==null) {
                check(valid());create(relative,content);check(valid());check(read(relative)==content)
            } else check(previous==content) { "Workspace asset changed; refusing to overwrite" }
            paths[key]=relative
        }
        return buildJsonObject { paths.forEach { (k,v)->put(k,v) } }.toString()
    }
}
