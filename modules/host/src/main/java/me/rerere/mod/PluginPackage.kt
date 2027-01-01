package me.rerere.mod

import java.io.*
import java.security.MessageDigest
import java.util.zip.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.Access
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.*

internal fun ByteArray.digest() = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }
internal fun InputStream.bounded(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        require(result.size() + n <= limit) { "Size limit exceeded" }
        result.write(buffer,0,n)
    }
    return result.toByteArray()
}

internal data class BundleInfo(val spec: PluginManifest, val source: String, val handlers: Map<String,String>, val icon: ByteArray?, val resources:Map<String,String>)
internal object PluginPackage {
    const val MAX = 4 * 1024 * 1024
    fun read(bytes: ByteArray): BundleInfo {
        require(bytes.size in 22..MAX)
        val directory=ZipStructure.read(bytes)
        val count=directory.size
        val data = linkedMapOf<String,ByteArray>()
        var remaining = MAX
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val expected=directory.getOrNull(data.size) ?: error("Unexpected local ZIP entry")
                val name = entry.name
                require(name==expected.name)
                require(name.length in 1..256 && name.removeSuffix("/").split('/').all {
                    it.matches(Regex("[A-Za-z0-9_][a-zA-Z0-9._-]*"))
                }) { "Invalid path" }
                require(name !in data && data.size < count)
                val payload = zip.bounded(minOf(remaining, if (name.endsWith(".png")) 256*1024 else 96*1024))
                require(!entry.isDirectory || payload.isEmpty())
                remaining -= payload.size
                data[name] = payload
                zip.closeEntry()
                require(payload.size.toLong()==expected.size && entry.crc==expected.crc && entry.compressedSize==expected.compressed)
            }
        }
        require(data.size==count)
        val keys=data.keys.associateWith { it.removeSuffix("/").lowercase(java.util.Locale.ROOT) }
        require(keys.values.distinct().size==keys.size) { "Ambiguous archive path" }
        for((path,folded) in keys) if(!path.endsWith('/')) {
            require(keys.values.none { it.startsWith("$folded/") }) { "File used as archive directory" }
        }
        val raw = data.getValue("plugin.json").decodeToString(throwOnInvalidSequence=true)
        val spec = PluginManifest.parse(raw)
        require(spec.contributions.isNotEmpty() && Access.RUN.key in spec.permissions)
        require(spec.permissions.all { key -> Access.entries.any { it.key == key } })
        val scripts = spec.contributions.associate { item ->
            val script = data.getValue("scripts/${item.key}.js").decodeToString(throwOnInvalidSequence=true)
            require(script.isNotBlank())
            item.key to script
        }
        val icon = spec.icon?.let { require(it.endsWith(".png")); data.getValue(it) }
        val resources=data.filterKeys { it.startsWith("workspace/") && !it.endsWith('/') }.map { (path,content) ->
            val name=path.removePrefix("workspace/")
            require(name.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,96}")))
            name to content.decodeToString(throwOnInvalidSequence=true)
        }.toMap()
        return BundleInfo(spec,raw,scripts,icon,resources).also { CompatiblePackage.validateNative(it,data.keys) }
    }
}

/** Only the exact public GitHub release asset path can be used as a remote package source. */
internal object GitHubSource {
    val client by lazy { OkHttpClient.Builder().followRedirects(false).callTimeout(10,java.util.concurrent.TimeUnit.SECONDS).build() }
    private fun fetch(url: String, max: Int, client:OkHttpClient=this.client): ByteArray {
        var target=url.toHttpUrl()
        repeat(4) {
            require(target.isHttps && target.port==443 && target.username.isEmpty() && target.password.isEmpty())
            require(target.host in setOf("api.github.com","github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","cdn.jsdelivr.net"))
            client.newCall(Request.Builder().url(target).build()).execute().use { res ->
                if (res.isRedirect) target = requireNotNull(target.resolve(requireNotNull(res.header("Location"))))
                else {
                    // A public release can be unavailable/rate-limited on the primary HTTP route.
                    // Only transport/status failures are eligible for the existing verified mirror.
                    if(!res.isSuccessful) throw IOException("HTTP ${res.code}")
                    return res.body.byteStream().bounded(max)
                }
            }
        }
        error("Redirect limit")
    }
    fun normalize(input: String): String {
        val s=input.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
        require(s.matches(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_][A-Za-z0-9_.-]*(/releases/(latest|tag/[A-Za-z0-9_-][A-Za-z0-9_.-]*))?")))
        return s
    }
    fun mirrored(repo:String,tag:String,client:OkHttpClient=this.client):ByteArray {
        require(tag.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")))
        return fetch("https://cdn.jsdelivr.net/gh/${Marketplace.source(repo)}@main/packages/$tag.zip",PluginPackage.MAX,client)
    }
    fun catalog(repo:String):ByteArray = try { apiCatalog(repo) } catch (_:java.io.IOException) {
        fetch("https://cdn.jsdelivr.net/gh/${Marketplace.source(repo)}@main/index.json",1024*1024)
    } catch (_:IllegalArgumentException) {
        fetch("https://cdn.jsdelivr.net/gh/${Marketplace.source(repo)}@main/index.json",1024*1024)
    }
    private fun apiCatalog(repo:String):ByteArray {
        val path=Marketplace.source(repo)
        val url="https://api.github.com/repos/$path/contents/index.json?ref=main"
        val metadata=Json.parseToJsonElement(fetch(url,1600*1024).decodeToString()).jsonObject
        require(metadata.getValue("encoding").jsonPrimitive.content=="base64")
        return java.util.Base64.getMimeDecoder().decode(metadata.getValue("content").jsonPrimitive.content)
    }
    fun download(input: String,client:OkHttpClient=this.client): ByteArray {
        val src=normalize(input)
        val repo=src.substringBefore("/releases/")
        val tag=src.substringAfter("/releases/tag/","")
        val path=if(tag.isBlank()) "latest" else "tags/$tag"
        val response=Json.parseToJsonElement(fetch("https://api.github.com/repos/$repo/releases/$path",1024*1024,client).decodeToString()).jsonObject
        val asset=response.getValue("assets").jsonArray.map { it.jsonObject }.single {
            it.getValue("name").jsonPrimitive.content.endsWith(".zip",true)
        }
        val url=asset.getValue("browser_download_url").jsonPrimitive.content
        require(url.startsWith("https://github.com/$repo/releases/download/",ignoreCase=true))
        val bytes=fetch(url,PluginPackage.MAX,client)
        require(asset["digest"]?.jsonPrimitive?.contentOrNull=="sha256:${bytes.digest()}") { "Missing or incorrect GitHub digest" }
        return bytes
    }
}
