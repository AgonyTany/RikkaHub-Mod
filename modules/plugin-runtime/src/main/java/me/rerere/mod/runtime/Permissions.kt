package me.rerere.mod.runtime

import android.util.AtomicFile
import kotlinx.coroutines.Job
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.PluginManifest
import java.io.File

@Serializable enum class Mode { STANDARD, DEVELOPER }
@Serializable enum class Choice { INHERIT, ASK, ALLOW, DENY }

enum class Access(val key: String, val advanced: Boolean = false, val prompt: Boolean = true) {
    RUN("script.run", prompt = false), STORE("storage.own", prompt = false),
    CHAT("chat.current"), HISTORY("chat.history"), FILE_READ("files.read"), FILE_WRITE("files.write"),
    NETWORK("network"), SHELL("shell"), MODEL("model.invoke"), TOOLS("tools.invoke"),
    MEMORY("memory"), NOTIFY("notify"), BACKGROUND("background"), UI("ui.extend"),
    LAYOUT("ui.replace", true), REQUEST("request.modify", true), RESPONSE("response.modify", true),
    HOOK("hook.install", true), SETTINGS("settings.modify", true), SERVICE("service.publish", true)
}

@Serializable data class Rule(val mode: Mode? = null, val choices: Map<String, Choice> = emptyMap())
@Serializable data class Policy(
    val mode: Mode = Mode.STANDARD,
    val defaults: Map<String,Choice> = emptyMap(),
    val plugins: Map<String, Rule> = emptyMap(),
    val schema: Int = 1,
)

/** Host-computed digest of the verified package, never a field supplied by the manifest. */
data class Identity(val id: String, val digest: String) {
    init { require(digest.matches(Regex("[0-9a-f]{64}"))) }
    val key get() = "$id:$digest"
}

/** A settings draft is bound to one engine, policy revision and optional verified package. */
class PermissionEdit internal constructor(
    internal val engine: PermissionEngine,
    internal val revision: Long,
    val subject: Identity?,
    val rule: Rule,
)
class PermissionEditConflict : IllegalStateException("Permission settings changed")

interface PolicyStore {
    fun load(): String?
    fun save(value: String)
    /** True when an existing policy must not be replaced by first-use defaults. */
    fun requiresExistingPolicy(): Boolean = false
    fun requiresCompletePolicy(): Boolean = false
    fun initialize(value: String) = Unit
    fun migrate(value: String) = Unit
}

class LocalPolicyStore(private val directory: File,markerDirectory:File=directory) : PolicyStore {
    private val file = AtomicFile(File(directory, "plugin-permissions-v1.json"))
    private val marker = File(markerDirectory,"plugin-policy-initialized-v1")
    private val completeMarker = File(markerDirectory,"plugin-policy-complete-v1")
    private fun mark(file:File) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        check(file.isFile || file.createNewFile() || file.isFile) { "Cannot record policy format" }
    }
    override fun requiresCompletePolicy()=completeMarker.exists()
    override fun requiresExistingPolicy() = marker.exists() || requiresCompletePolicy() || File(directory,"plugins/index.json").exists()
    override fun initialize(value:String) = save(value)
    override fun migrate(value:String) { if(!requiresCompletePolicy()) save(value) }
    override fun load(): String? {
        // System backup/transfer does not carry noBackupFilesDir. An older system
        // snapshot or unmarked legacy installation cannot prove this device's
        // prior approvals. Keep its file untouched and require the existing
        // explicit recovery/review path rather than silently adopting it.
        val local = marker.isFile || completeMarker.isFile
        val present = listOf(file.baseFile, File(file.baseFile.path + ".bak"), File(file.baseFile.path + ".new")).any(File::exists)
        check(local || !present) { "Plugin policy requires local review" }
        return try {
            file.readFully().decodeToString(throwOnInvalidSequence=true).also { mark(marker) }
        } catch (_: java.io.FileNotFoundException) {
            check(!file.baseFile.exists()) { "Unreadable plugin policy" }; null
        }
    }
    override fun save(value: String) {
        // Record the requirement first; absent data after an interrupted write must fail closed.
        mark(marker)
        mark(completeMarker)
        val out = file.startWrite()
        try {
            out.write(value.toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out); throw e
        }
    }
}

class PermissionEngine(private val store: PolicyStore) {
    private val storedJson=Json { encodeDefaults=true }
    private val identityKey=Regex("[a-z][a-z0-9_-]*(?:[.][a-z0-9_-]+)*:[0-9a-f]{64}")
    private val accessKeys=Access.entries.mapTo(hashSetOf()) { it.key }
    private fun validateUniqueFields(text:String) {
        // Tree parsing alone collapses repeated fields. Validate names as decoded JSON
        // strings before handing the document to the ordinary serializer.
        val stack=mutableListOf<MutableSet<String>?>()
        var i=0
        while(i<text.length) {
            when(text[i]) {
                '{','[' -> { stack.add(if(text[i]=='{') hashSetOf() else null);require(stack.size<=16);i++ }
                '}',']' -> { require(stack.isNotEmpty());stack.removeAt(stack.lastIndex);i++ }
                '"' -> {
                    val start=i++
                    while(i<text.length && text[i]!='"') {
                        if(text[i]=='\\') i++
                        i++
                    }
                    require(i<text.length);i++
                    var end=i
                    while(end<text.length && text[end].isWhitespace()) end++
                    if(end<text.length && text[end]==':') {
                        val keys=requireNotNull(stack.lastOrNull())
                        val key=Json.parseToJsonElement(text.substring(start,i)).jsonPrimitive
                        require(key.isString && keys.add(key.content)) { "Duplicate policy field" }
                    }
                }
                else -> i++
            }
        }
        require(stack.isEmpty())
    }
    private fun parse(text: String): Policy {
        validateUniqueFields(text)
        val raw=Json.parseToJsonElement(text).jsonObject
        val p=storedJson.decodeFromJsonElement(Policy.serializer(),raw)
        require(p.schema==1)
        require(p.defaults.keys.all(accessKeys::contains))
        require(p.plugins.all { (key,rule) ->
            key.substringBefore(':').length in 1..96 && identityKey.matches(key) &&
                rule.choices.keys.all(accessKeys::contains)
        })
        // Accept the two representations actually written by this app: full schema
        // with defaults, or the old nonempty sparse serializer representation.
        // Equality of typed trees also rejects coerced primitive types, partial
        // schema records, and otherwise ambiguous all-default sparse documents.
        val complete=storedJson.encodeToJsonElement(Policy.serializer(),p)
        val legacy=Json.encodeToJsonElement(Policy.serializer(),p)
        require(raw==complete || !store.requiresCompletePolicy() && raw.isNotEmpty() && raw==legacy) { "Incomplete policy declaration" }
        return p
    }
    private fun closed()=Policy(defaults=Access.entries.associate { it.key to Choice.DENY })
    private var healthy=true
    private var rules = try {
        val text=store.load()
        if(text==null) {
            check(!store.requiresExistingPolicy()) { "Existing policy missing" }
            Policy().also { store.initialize(encode(it)) }
        } else parse(text).also { store.migrate(encode(it)) }
    } catch (_:Exception) {
        healthy=false
        closed()
    }
    private var epoch = 0L
    private var epochEnd = Job()
    private fun encode(p: Policy) = storedJson.encodeToString(Policy.serializer(),p)
    @Synchronized fun snapshot() = parse(encode(rules))
    @Synchronized fun isHealthy()=healthy
    /** Called under the engine monitor. A failed persistence never ends an epoch. */
    private fun persist(next:Policy):Job {
        val text=encode(next)
        val copy=parse(text)
        store.save(text)
        rules=copy
        healthy=true
        val previous=epochEnd
        epochEnd=Job()
        epoch++
        return previous
    }
    fun replace(next: Policy) {
        val ended=synchronized(this) {
            check(healthy) { "Recover unavailable plugin policy explicitly" }
            persist(next)
        }
        ended.cancel()
    }
    @Synchronized fun beginEdit(subject: Identity?): PermissionEdit {
        check(healthy) { "Recover unavailable plugin policy explicitly" }
        val current=snapshot()
        val rule=if(subject==null) Rule(current.mode,current.defaults) else current.plugins[subject.key] ?: Rule()
        return PermissionEdit(this,epoch,subject,rule)
    }
    fun applyEdit(edit:PermissionEdit,rule:Rule) {
        val ended=synchronized(this) {
            if(!healthy || edit.engine!==this || edit.revision!=epoch) throw PermissionEditConflict()
            val subject=edit.subject
            val next=if(subject==null) rules.copy(mode=checkNotNull(rule.mode),defaults=rule.choices)
                else rules.copy(plugins=rules.plugins+(subject.key to rule))
            persist(next)
        }
        ended.cancel()
    }
    /** Explicit recovery never restores old grants or automatically approves script execution. */
    fun recover() {
        val ended=synchronized(this) {
            check(!healthy)
            persist(Policy(defaults=mapOf(Access.RUN.key to Choice.ASK,Access.STORE.key to Choice.ASK)))
        }
        ended.cancel()
    }
    @Synchronized internal fun revision() = epoch
    @Synchronized internal fun lifetime(revision:Long):Job? = epochEnd.takeIf { revision==epoch }
    @Synchronized fun decide(subject: Identity, manifest: PluginManifest, key: String): Choice {
        if (!healthy || subject.id != manifest.id || key !in manifest.permissions) return Choice.DENY
        val access = Access.entries.singleOrNull { it.key == key } ?: return Choice.DENY
        val rule = rules.plugins[subject.key]
        val mode = rule?.mode ?: rules.mode
        if (access.advanced && mode != Mode.DEVELOPER) return Choice.DENY
        val selected = rule?.choices?.get(key)?.takeUnless { it == Choice.INHERIT }
            ?: rules.defaults[key]?.takeUnless { it == Choice.INHERIT }
        return selected ?: if (access.prompt) Choice.ASK else Choice.ALLOW
    }
}
