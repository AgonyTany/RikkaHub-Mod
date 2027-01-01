package me.rerere.mod.runtime

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The existing native skill origin argument, shared with the app's skill metadata reader. */
object NativeSkillMetadata {
    const val SERVER_ARGUMENT = "server"

    /** A configured server-backed skill carries its server label; local skills do not. */
    fun server(arguments: JsonObject): String? =
        (arguments[SERVER_ARGUMENT] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}
