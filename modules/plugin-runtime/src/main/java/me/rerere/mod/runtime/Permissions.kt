package me.rerere.mod.runtime

import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

interface PolicyStore {
    fun load(): String?
    fun save(value: String)
}

class LocalPolicyStore(directory: File) : PolicyStore {
    private val file = AtomicFile(File(directory, "plugin-permissions-v1.json"))
    override fun load(): String? = try {
        file.readFully().toString(Charsets.UTF_8)
    } catch (_: java.io.FileNotFoundException) {
        check(!file.baseFile.exists()) { "Unreadable plugin policy" }; null
    }
    override fun save(value: String) {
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
    private fun parse(text: String): Policy {
        val p = Json.decodeFromString(Policy.serializer(),text)
        require(p.schema == 1)
        return p
    }
    private var rules = store.load()?.let(::parse) ?: Policy()
    private var epoch = 0L
    private fun encode(p: Policy) = Json.encodeToString(Policy.serializer(),p)
    @Synchronized fun snapshot() = parse(encode(rules))
    @Synchronized fun replace(next: Policy) {
        val text = encode(next)
        val copy = parse(text)
        store.save(text)
        rules = copy
        epoch++
    }
    @Synchronized internal fun revision() = epoch
    @Synchronized fun decide(subject: Identity, manifest: PluginManifest, key: String): Choice {
        if (subject.id != manifest.id || key !in manifest.permissions) return Choice.DENY
        val access = Access.entries.singleOrNull { it.key == key } ?: return Choice.DENY
        val rule = rules.plugins[subject.key]
        val mode = rule?.mode ?: rules.mode
        if (access.advanced && mode != Mode.DEVELOPER) return Choice.DENY
        val selected = rule?.choices?.get(key)?.takeUnless { it == Choice.INHERIT }
            ?: rules.defaults[key]?.takeUnless { it == Choice.INHERIT }
        return selected ?: if (access.prompt) Choice.ASK else Choice.ALLOW
    }
}
