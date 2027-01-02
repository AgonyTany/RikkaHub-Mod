package me.rerere.mod

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.Locale

object UpdateSources {
    const val api="https://api.github.com/repos/AgonyTany/RikkaHub-Mod/releases/latest"
    const val rawFeed="https://raw.githubusercontent.com/AgonyTany/RikkaHub-Mod/updates/original.json"
    const val mirror="https://cdn.jsdelivr.net/gh/AgonyTany/RikkaHub-Mod@updates/original.json"
    const val proxyFeed="https://ghproxy.net/https://raw.githubusercontent.com/AgonyTany/RikkaHub-Mod/updates/original.json"
    private fun release(text:String):String {
        val root=Json.parseToJsonElement(text).jsonObject
        require(!root.getValue("draft").jsonPrimitive.boolean && !root.getValue("prerelease").jsonPrimitive.boolean)
        val tag=root.getValue("tag_name").jsonPrimitive.content
        val v=tag.removePrefix("v")
        require(tag=="v$v")
        val file="RikkaHub-Mod-$v-arm64-v8a.apk"
        val asset=root.getValue("assets").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content==file }
        val url=asset.getValue("browser_download_url").jsonPrimitive.content
        val bytes=asset.getValue("size").jsonPrimitive.long
        require(bytes>0 && asset.getValue("state").jsonPrimitive.content=="uploaded")
        UpdateChannel.validate(v,file,url)
        return buildJsonObject {
            put("version",v);put("publishedAt",root.getValue("published_at"))
            put("changelog",root["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
            putJsonArray("downloads") { addJsonObject {
                put("name",file);put("url",url);put("size",String.format(Locale.ROOT,"%.1f MB",bytes/1048576.0))
            } }
        }.toString()
    }
    suspend fun <T> read(fetch:suspend (String)->String, parse:(String)->T): T {
        var last:Exception?=null
        for (source in listOf(api,UpdateChannel.feed,rawFeed,mirror,proxyFeed)) {
            try {
                val text=fetch(source)
                val raw=if(source==api) release(text) else text
                val data=Json.parseToJsonElement(raw).jsonObject
                Instant.parse(data.getValue("publishedAt").jsonPrimitive.content)
                val item=data.getValue("downloads").jsonArray.single().jsonObject
                UpdateChannel.validate(data.getValue("version").jsonPrimitive.content,item.getValue("name").jsonPrimitive.content,item.getValue("url").jsonPrimitive.content)
                return parse(raw)
            } catch (cancel:CancellationException) { throw cancel }
            catch (e:Exception) { last=e }
        }
        throw java.io.IOException("Failed to fetch update info",last)
    }
}
