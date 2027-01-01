package me.rerere.mod

import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessagePart
import java.util.regex.Matcher

internal const val INLINE_REFERENCE_FIELD = "rikka_mod_refs_v1"

internal data class StoredReference(val start: Int, val item: Mention) {
    val end: Int get() = start + item.name.length
}

/** One decoder for archived selections and transformations. Never infer a reference from plain text. */
internal fun storedReferences(text: String, refs: JsonArray?): List<StoredReference> {
    var from = 0
    val seen = mutableSetOf<String>()
    return buildList {
        for (element in refs.orEmpty().take(128)) {
            val parsed = runCatching {
                val obj = element.jsonObject
                fun get(key: String) = obj.getValue(key).jsonPrimitive.content
                StoredReference(get("start").toInt(), Mention(get("type"), get("id"), get("name")))
            }.getOrNull() ?: continue
            if (parsed.start < from || parsed.start > text.length ||
                !text.startsWith(parsed.item.name, parsed.start) || !seen.add(parsed.item.key)) continue
            add(parsed)
            from = parsed.end
        }
    }
}

internal fun referenceMetadata(metadata: JsonObject?, refs: JsonArray): JsonObject? {
    val values = metadata.orEmpty().toMutableMap()
    values.remove(INLINE_REFERENCE_FIELD)
    if (refs.isNotEmpty()) values[INLINE_REFERENCE_FIELD] = refs
    return values.takeIf { it.isNotEmpty() }?.let(::JsonObject)
}

private fun List<StoredReference>.toJson() = buildJsonArray {
    for (ref in this@toJson) addJsonObject {
        put("start", ref.start)
        put("type", ref.item.type)
        put("id", ref.item.id)
        put("name", ref.item.name)
    }
}

private val providerBoundKeys = setOf("thoughtSignature", "interactions_signature", "signature",
    "claude_redacted_data", "reasoning_id", "encrypted_content", "openrouter_reasoning_details")

/** Signed/encrypted provider parts must be returned with their original text/metadata together. */
fun UIMessagePart.hasProviderBoundContent(): Boolean =
    metadata?.keys?.any { it in providerBoundKeys } == true

/**
 * Native Regex replacement, retaining only explicitly selected labels whose complete original
 * UTF-16 span survives contiguously. Captures can move a span; repeated captures keep the
 * first occurrence. A changed/deleted label cannot silently activate ordinary same-name text.
 */
fun UIMessagePart.Text.replaceRegexPreservingReferences(regex: Regex, replacement: String): UIMessagePart.Text {
    val refs = storedReferences(text, metadata?.get(INLINE_REFERENCE_FIELD) as? JsonArray)
    if (refs.isEmpty()) {
        val result = text.replace(regex, replacement)
        return if (result == text) this else copy(text = result,
            metadata = if (metadata?.containsKey(INLINE_REFERENCE_FIELD) == true)
                referenceMetadata(metadata, JsonArray(emptyList())) else metadata)
    }

    val matcher = regex.toPattern().matcher(text)
    if (!matcher.find()) return this
    val output = StringBuffer(text.length)
    val placed = linkedMapOf<String, StoredReference>()
    data class CopySpan(val start: Int, val end: Int, val destination: Int)
    var pending: CopySpan? = null
    fun flushCopies() {
        val span = pending ?: return
        for (ref in refs) {
            if (ref.start >= span.end) break
            if (ref.start >= span.start && ref.end <= span.end && ref.item.key !in placed) {
                placed[ref.item.key] = ref.copy(start = span.destination + ref.start - span.start)
            }
        }
        pending = null
    }
    fun copied(start: Int, end: Int, destination: Int) {
        if (start >= end) return
        val previous = pending
        if (previous != null && previous.end == start &&
            previous.destination + previous.end - previous.start == destination) {
            pending = previous.copy(end = end)
        } else {
            flushCopies()
            pending = CopySpan(start, end, destination)
        }
    }

    var from = 0
    do {
        val start = matcher.start()
        val end = matcher.end()
        copied(from, start, output.length)
        val replacementStart = output.length + start - from
        // Let Matcher implement the original Java/Kotlin replacement grammar and errors.
        matcher.appendReplacement(output, replacement)
        val hadGroup = mapReplacementOrigins(matcher, replacement, replacementStart, ::copied)
        // A literal no-op is still the exact original text. Captures, however, are
        // tracked by their own source even when equal visible names have traded places.
        if (!hadGroup && output.substring(replacementStart) == text.substring(start, end)) {
            copied(start, end, replacementStart)
        }
        from = end
    } while (matcher.find())
    copied(from, text.length, output.length)
    matcher.appendTail(output)
    flushCopies()
    val result = output.toString()
    val updated = placed.values.sortedBy { it.start }
    // No inference via a name search, including overlapping/duplicate archived ranges.
    val newRefs = updated.filter { result.startsWith(it.item.name, it.start) }.toJson()
    val newMetadata = referenceMetadata(metadata, newRefs)
    return if (result == text && newMetadata == metadata) this else copy(text = result, metadata = newMetadata)
}

/**
 * Matcher's appendReplacement above already validates and expands the template. Track the
 * output offsets of its copied capture ranges without changing that expansion: literals and
 * escaped characters do not carry provenance; unmatched captures produce zero characters.
 */
private fun mapReplacementOrigins(
    matcher: Matcher,
    replacement: String,
    destination: Int,
    copied: (Int, Int, Int) -> Unit,
): Boolean {
    var i = 0
    var offset = destination
    var hadGroup = false
    while (i < replacement.length) {
        when (replacement[i++]) {
            '\\' -> { i++; offset++ }
            '$' -> {
                hadGroup = true
                val start: Int
                val end: Int
                if (replacement[i] == '{') {
                    val close = replacement.indexOf('}', i + 1)
                    val name = replacement.substring(i + 1, close)
                    i = close + 1
                    start = matcher.start(name)
                    end = matcher.end(name)
                } else {
                    var group = replacement[i++].digitToInt()
                    while (i < replacement.length && replacement[i] in '0'..'9') {
                        val next = group * 10 + replacement[i].digitToInt()
                        if (next > matcher.groupCount()) break
                        group = next
                        i++
                    }
                    start = matcher.start(group)
                    end = matcher.end(group)
                }
                if (start >= 0) {
                    copied(start, end, offset)
                    offset += end - start
                }
            }
            else -> offset++
        }
    }
    return hadGroup
}
