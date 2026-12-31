package me.rerere.mod

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.Access

/** A deliberately narrow offline converter. No source file is executed or extracted. */
internal object CompatiblePackage {
    private const val SCHEMA="https://agent-plugins.org/schemas/1.0.0/plugin.schema.json"
    private val hidden=setOf(".codex-plugin",".claude-plugin",".dsh",".agents")
    private val segment=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")
    private val skillName=Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
    private val packageName=Regex("(?:@[a-z0-9][a-z0-9_-]{0,63}/)?[a-z0-9][a-z0-9_.-]{0,95}")
    internal fun validName(value:String)=value.length in 1..128 && packageName.matches(value)
    private fun validSkillName(value:String)=value.length in 1..64 && skillName.matches(value)
    private val metadata=setOf("name","version","description","author","homepage","repository","license","keywords")
    class Unsupported : IllegalArgumentException("Unsupported third-party plugin")
    class Unrecognized : IllegalArgumentException("Unrecognized third-party plugin")
    private fun need(ok:Boolean) { if(!ok) throw Unsupported() }
    private fun text(bytes:ByteArray)=bytes.decodeToString(throwOnInvalidSequence=true)
    private fun json(bytes:ByteArray):JsonObject {
        // kotlinx.serialization's tree representation would lose duplicate fields.
        // Bound nesting and reject duplicate keys before creating that representation.
        val raw=text(bytes)
        val stack=mutableListOf<MutableSet<String>?>()
        var i=0
        while(i<raw.length) {
            when(raw[i]) {
                '{','[' -> {
                    stack.add(if(raw[i]=='{') hashSetOf() else null)
                    need(stack.size<=32);i++
                }
                '}',']' -> {need(stack.isNotEmpty());stack.removeAt(stack.lastIndex);i++}
                '"' -> {
                    val start=i++
                    while(i<raw.length && raw[i]!='"') {
                        if(raw[i]=='\\') i++
                        i++
                    }
                    need(i<raw.length);i++
                    var end=i
                    while(end<raw.length && raw[end].isWhitespace()) end++
                    if(end<raw.length && raw[end]==':') {
                        val keys=stack.lastOrNull() ?: throw Unsupported()
                        need(keys.add(string(Json.parseToJsonElement(raw.substring(start,i)))))
                    }
                }
                else -> i++
            }
        }
        need(stack.isEmpty())
        return Json.parseToJsonElement(raw).jsonObject
    }
    private fun string(value:JsonElement?):String {
        val p=value as? JsonPrimitive ?: throw Unsupported()
        need(p.isString)
        return p.content
    }

    /** The native reader is intentionally unchanged (no hidden paths allowed there). */
    private data class Archive(val files:Map<String,ByteArray>,val safePaths:Boolean)
    private fun read(payload:ByteArray):Archive {
        need(payload.size in 22..PluginPackage.MAX)
        val end=payload.size-22
        fun word(i:Int)=(payload[i].toInt() and 255) or ((payload[i+1].toInt() and 255) shl 8)
        val count=word(end+10)
        need(word(end)==0x4b50 && word(end+2)==0x0605 && word(end+4)==0 && word(end+6)==0 &&
            word(end+20)==0 && count in 1..160 && count==word(end+8))
        val all=linkedMapOf<String,ByteArray>(); val names=hashSetOf<String>(); var remaining=PluginPackage.MAX; var seen=0; var safePaths=true
        ZipInputStream(payload.inputStream()).use { zip ->
            while(true) {
                val item=zip.nextEntry ?: break
                val name=item.name.trimEnd('/')
                val segments=name.split('/')
                // Only bounded in-memory inspection here. Never extract source paths.
                // Classify a recognized third-party package separately from an unknown broken native ZIP.
                if(name.length !in 1..256 || !segments.withIndex().all { (i,s)->segment.matches(s) || i<=1 && s in hidden }) safePaths=false
                if(!names.add(name.lowercase(java.util.Locale.ROOT))) safePaths=false
                need(++seen<=count)
                val content=zip.bounded(minOf(remaining,96*1024))
                remaining-=content.size
                need(!item.isDirectory || content.isEmpty())
                if(!item.isDirectory) all.putIfAbsent(name,content)
                zip.closeEntry()
            }
        }
        need(seen==count)
        // Optional single enclosing package directory (e.g. a source ZIP).
        val prefix=all.keys.firstOrNull()?.substringBefore('/')
        val files=if(prefix!=null && prefix !in hidden && all.keys.all { it.startsWith("$prefix/") })
            all.mapKeys { it.key.removePrefix("$prefix/") } else all
        if(files.keys.any { name -> files.keys.any { it!=name && it.startsWith("$name/") } }) safePaths=false
        return Archive(files,safePaths)
    }

    private fun recognized(files:Map<String,ByteArray>):Boolean {
        if(".codex-plugin/plugin.json" in files || ".claude-plugin/plugin.json" in files) return true
        fun candidate(path:String)=files[path]?.let { runCatching { json(it) }.getOrNull() }
        if((candidate("plugin.json")?.get("${'$'}schema") as? JsonPrimitive)?.content==SCHEMA) return true
        val npm=candidate("package.json") ?: return false
        val dsh=npm["dsh"] as? JsonObject
        return files.keys.any { it.startsWith(".dsh/skills/") || it.startsWith(".agents/skills/") } ||
            dsh?.keys?.any { it=="bundle" || it=="profile" }==true
    }

    fun convert(payload:ByteArray):ByteArray {
        val archive=try { read(payload) } catch(_:Exception){throw Unrecognized()}
        if(!recognized(archive.files)) throw Unrecognized()
        return try {
            need(archive.safePaths)
            convertFiles(archive.files)
        } catch(e:Unsupported){throw e}
        catch(_:Exception){throw Unsupported()}
    }

    private fun convertFiles(files:Map<String,ByteArray>):ByteArray {
        val markers=listOf("plugin.json",".codex-plugin/plugin.json",".claude-plugin/plugin.json").filter { it in files }
        val dshRoots=listOf(".dsh/skills",".agents/skills").filter { root->files.keys.any { it.startsWith("$root/") } }
        need(markers.size<=1 && (markers.isEmpty() || dshRoots.isEmpty() && "package.json" !in files))
        val marker=markers.singleOrNull()
        val family=when(marker) {
            "plugin.json",".codex-plugin/plugin.json" -> "codex"
            ".claude-plugin/plugin.json" -> "claude"
            else -> "dsh"
        }
        val manifestPath=marker ?: "package.json"
        val manifest=json(files[manifestPath] ?: throw Unsupported())
        val name=string(manifest["name"])
        val version=string(manifest["version"])
        need(validName(name))
        val roots:List<String>
        if(marker==null) {
            // DSH npm/Cordis bundles are executable Node plugins, not static skill exports.
            need(dshRoots.size==1 && manifest.keys.all { it in metadata || it=="private" })
            roots=dshRoots
        } else {
            need(manifest.keys.all { it in metadata || it in setOf("skills","interface","displayName","${'$'}schema") })
            if(marker=="plugin.json") need(string(manifest["${'$'}schema"])==SCHEMA)
            val declared=manifest["skills"]
            roots=when(declared) {
                null -> listOf("skills")
                is JsonArray -> declared.map(::string)
                else -> listOf(string(declared))
            }.map { it.removePrefix("./").trimEnd('/') }
            need(roots.isNotEmpty() && roots.size<=16 && roots.distinct().size==roots.size)
            need(roots.all { it.length<=128 && it.split('/').all(segment::matches) })
            need(roots.none { r->roots.any { it!=r && it.startsWith("$r/") } })
            if(marker=="plugin.json") need(roots==listOf("skills"))
        }
        // The file list itself is the capability gate, independent of the manifest.
        // Only the exact static skill entry points and inert root documentation are supported.
        val selected=linkedMapOf<String,Skill>()
        files.toSortedMap().forEach { (path,value) ->
            if(path==manifestPath || path.matches(Regex("(README|LICENSE|COPYING|NOTICE|CHANGELOG)([.](md|txt|rst))?",RegexOption.IGNORE_CASE))) return@forEach
            val root=roots.singleOrNull { path.startsWith("$it/") } ?: throw Unsupported()
            val rest=path.removePrefix("$root/")
            val id=if(family=="dsh" && rest.endsWith(".md") && '/' !in rest) rest.removeSuffix(".md") else {
                need(rest.endsWith("/SKILL.md") && rest.count { it=='/' }==1)
                rest.removeSuffix("/SKILL.md")
            }
            need(validSkillName(id) && id !in selected)
            selected[id]=parseSkill(id,text(value))
        }
        need(selected.size in 1..64)
        val spec=PluginManifest(
            id="compat.$family.p"+name.toByteArray().digest().take(48),
            name=name,version=version,category=Category.FUNCTION,api=PLUGIN_API,
            description="$family · static SKILL.md · manual selection only",
            permissions=listOf(Access.RUN.key),
            contributions=selected.toSortedMap().map { (id,skill)->Contribution("skill-$id",Kind.SKILL,description=skill.description) },
        ).also { it.validate() }
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun put(path:String,value:String) {
                // Stable output for unchanged source, independent of source entry timestamps.
                zip.putNextEntry(ZipEntry(path).apply { time=0L })
                zip.write(value.toByteArray());zip.closeEntry()
            }
            put("plugin.json",Json.encodeToString(PluginManifest.serializer(),spec))
            selected.toSortedMap().forEach { (id,skill)->
                put("scripts/skill-$id.js",constant(skill.body))
            }
        }
        return output.toByteArray().also { PluginPackage.read(it) }
    }

    /** The compatibility namespace is reserved, including on restore or native ZIP install. */
    fun validateNative(info:BundleInfo,files:Set<String>) {
        val spec=info.spec
        if(!spec.id.startsWith("compat.")) return
        try { validateReserved(info,files) }
        catch(_:Exception) { throw IllegalArgumentException("Invalid compatibility package") }
    }

    private fun validateReserved(info:BundleInfo,files:Set<String>) {
        val spec=info.spec
        val family=spec.id.split('.').getOrNull(1)
        need(family in setOf("codex","claude","dsh") && validName(spec.name))
        need(spec.id=="compat.$family.p"+spec.name.toByteArray().digest().take(48))
        need(spec.category==Category.FUNCTION && spec.dependencies.isEmpty() && spec.icon==null && info.resources.isEmpty())
        need(spec.permissions==listOf(Access.RUN.key))
        need(spec.contributions.size in 1..64 && spec.contributions.all {
            it.kind==Kind.SKILL && it.priority==0 && it.key.startsWith("skill-") && validSkillName(it.key.removePrefix("skill-"))
        })
        need(files.filterNot { it.endsWith('/') }.toSet()==setOf("plugin.json")+spec.contributions.map { "scripts/${it.key}.js" })
        info.handlers.values.forEach { script->
            need(script.startsWith("_ => (") && script.endsWith(')'))
            val body=string(Json.parseToJsonElement(script.removePrefix("_ => (").removeSuffix(")")))
            need(body.isNotBlank() && script==constant(body) && !dynamic(body))
        }
    }

    private fun dynamic(body:String)=Regex("!\\s*`|\\${'$'}\\{|\\${'$'}ARGUMENTS|\\${'$'}[0-9]").containsMatchIn(body)
    private fun constant(body:String):String {
        val literal=JsonPrimitive(body).toString().replace("\u2028","\\u2028").replace("\u2029","\\u2029")
        need(literal.length<=40*1024 && literal.toByteArray().size<=80*1024)
        return "_ => ($literal)"
    }

    private data class Skill(val description:String,val body:String)
    private fun parseSkill(id:String,input:String):Skill {
        val source=input.replace("\r\n","\n")
        need('\r' !in source && '\u0000' !in source)
        val lines=source.lines()
        need(lines.firstOrNull()=="---")
        val end=lines.drop(1).indexOf("---")+1
        need(end in 3..32)
        val header=linkedMapOf<String,String>()
        lines.subList(1,end).forEach { line ->
            if(line.isBlank()) return@forEach
            need(line==line.trimStart() && ':' in line)
            val key=line.substringBefore(':')
            val value=line.substringAfter(':').trim()
            need(key in setOf("name","description","user-invocable","disable-model-invocation") && key !in header && value.isNotBlank())
            header[key]=when {
                value.startsWith('"')->string(Json.parseToJsonElement(value))
                value.startsWith('\'')-> {
                    need(value.endsWith('\'') && value.length>=2)
                    value.substring(1,value.length-1).replace("''","'")
                }
                else -> value
            }
        }
        need(header["name"]==id && header["user-invocable"] in setOf(null,"true") &&
            header["disable-model-invocation"] in setOf(null,"true","false"))
        val desc=header["description"] ?: throw Unsupported()
        need(desc.length in 1..1024 && desc.none { it.isISOControl() } && desc.first() !in "|>&*!{[")
        val body=lines.drop(end+1).joinToString("\n").trim()
        need(body.isNotBlank() && !dynamic(body))
        return Skill(desc,body)
    }
}
