package me.rerere.mod

import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessagePart
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context

/** Only a picker selection can create a reference. Storage uses plain text + checked ranges. */
data class Mention(val type:String,val id:String,val name:String) {
    val key get() = "$type:$id"
    init {
        require(type in setOf("skill","plugin") && id.isNotBlank() && id.length<=256)
        require(name.isNotBlank() && name.length<=256 && name.none { it.isISOControl() || it in MARKERS })
    }
}
private val MARKERS='\uE000'..'\uF8FF'
private const val FIELD="rikka_mod_refs_v1"
data class Query(val start:Int,val type:String,val term:String)
fun extensionQuery(text:String,cursor:Int):Query? {
    if(cursor !in 1..text.length) return null
    val before=text.take(cursor)
    if(before.split("```").size % 2==0 || before.substringAfterLast('\n').count { it=='`' }%2!=0) return null
    val pos=before.indexOfLast { it in "#＃\$＄" }
    if(pos<0 || (pos>0 && !before[pos-1].isWhitespace() && before[pos-1] !in MARKERS)) return null
    val term=before.substring(pos+1)
    if(term.length>64 || term.firstOrNull()?.isDigit()==true || term.any { it.isWhitespace() || it in MARKERS || it in "#＃\$＄/`" }) return null
    return Query(pos,if(before[pos]=='#'||before[pos]=='＃') "plugin" else "skill",term)
}

class InlineRefs {
    private val known=mutableStateMapOf<Char,Mention>()
    private var cursor=MARKERS.first.code
    fun withoutTags(raw:String) = raw.filterNot { it in known }
    fun ids(raw:CharSequence)=raw.mapNotNull { known[it]?.key }.toSet()
    fun clear() { known.clear() }
    fun plain(s:String):String = if(s.none { it in known }) s else export(s).first
    private fun token(item:Mention,raw:CharSequence):Char? {
        known.entries.firstOrNull { it.value==item }?.let { return it.key }
        repeat(MARKERS.last.code-MARKERS.first.code+1) {
            val c=cursor.toChar()
            cursor=if(cursor==MARKERS.last.code) MARKERS.first.code else cursor+1
            if (c !in known && c !in raw) { known[c]=item;return c }
        }
        return null
    }
    fun insert(field:TextFieldState,range:TextRange,item:Mention) {
        val text=field.text.toString()
        if(range.end!=field.selection.end || !field.selection.collapsed) return
        val query=extensionQuery(text,range.end) ?: return
        if(query.start!=range.start || query.type!=item.type || !item.name.contains(query.term,true)) return
        val used=ids(text)
        if(used.size>=128 && item.key !in used) return
        val tag=if(item.key in used) "" else (token(item,text) ?: return).toString()
        field.edit { replace(range.start,range.end,tag);selection=TextRange(range.start+tag.length) }
    }
    fun export(raw:String):Pair<String,JsonArray> {
        if(known.isEmpty()) return raw to JsonArray(emptyList())
        val text=StringBuilder()
        val data=buildJsonArray {
            for (ch in raw) {
                val item=known[ch]
                if(item==null) {text.append(ch);continue}
                addJsonObject {put("start",text.length);put("type",item.type);put("id",item.id);put("name",item.name)}
                text.append(item.name)
            }
        }
        return text.toString() to data
    }
    fun message(raw:String,metadata:JsonObject?=null):UIMessagePart.Text {
        val (text,refs)=export(raw)
        val values=metadata.orEmpty().toMutableMap();values.remove(FIELD)
        if(refs.isNotEmpty()) values[FIELD]=refs
        return UIMessagePart.Text(text,if(values.isEmpty()) null else JsonObject(values))
    }
    fun restore(text:String,refs:JsonArray?):String {
        clear()
        if(refs.isNullOrEmpty()) return text
        val result=StringBuilder();var from=0
        val seen=mutableSetOf<String>()
        for(e in refs.take(128)) {
            val parsed=runCatching {
                val v=e.jsonObject
                fun get(k:String)=v.getValue(k).jsonPrimitive.content
                get("start").toInt() to Mention(get("type"),get("id"),get("name"))
            }.getOrNull() ?: continue
            val (start,ref)=parsed
            if(start<from || start>text.length || !text.startsWith(ref.name,start) || !seen.add(ref.key)) continue
            val token=token(ref,text) ?: continue
            result.append(text,from,start).append(token);from=start+ref.name.length
        }
        return result.append(text,from,text.length).toString()
    }
    fun restore(part:UIMessagePart.Text):String = restore(part.text,part.metadata?.get(FIELD) as? JsonArray)
    val guard=InputTransformation {
        // A pasted marker is only text. Do not let the clipboard manufacture an active reference.
        for(i in changes.changeCount-1 downTo 0) {
            val range=changes.getRange(i)
            val inserted=asCharSequence().subSequence(range.min,range.max).toString()
            if(inserted.any { it in known }) replace(range.min,range.max,export(inserted).first)
        }
    }
    internal fun active(raw:CharSequence) = raw.mapNotNull { known[it] }.distinctBy { it.key }
    internal fun iconOffsets(raw:CharSequence,keys:Set<String>):Map<Int,String> {
        var offset=0
        return buildMap {
            for(c in raw) {
                val ref=known[c]
                if(ref==null) {offset++; continue}
                if(ref.key in keys) { put(offset,ref.key);offset++ }
                offset+=ref.name.length+1
            }
        }
    }
    fun display(color:Color,icons:Set<String> = emptySet()) = OutputTransformation {
        if (known.isEmpty()) return@OutputTransformation
        val raw=asCharSequence().toString()
        for(i in length-1 downTo 0) {
            val item=known[asCharSequence()[i]] ?: continue
            val label=(if(item.key in icons) "\u3000" else "")+item.name+"\u2009"
            replace(i,i+1,label)
        }
        var offset=0
        for (c in raw) {
            val item=known[c]
            if(item==null) {offset++;continue}
            if(item.key in icons) offset++
            val end=offset+item.name.length
            if(end<=length) addStyle(SpanStyle(color=color),offset,end)
            offset=end+1
        }
    }
}

internal fun LibraryState.pluginMentions():List<Mention> =
    if (paused) emptyList() else rows.filter { row ->
        row.version.enabled && row.spec.contributions.any { it.kind==me.rerere.mod.plugins.Kind.CHAT_TOOL }
    }.mapNotNull { row ->
        // Native ZIPs predating the SDK can contain an otherwise valid name with
        // an inline marker character. One unusable label must not break the picker.
        runCatching { Mention("plugin",row.spec.id,row.spec.name) }.getOrNull()
    }

suspend fun pluginCandidates(context:Context):List<Mention> = withContext(Dispatchers.IO) {
    val library=Libraries.get(context);library.load()
    library.state.value.pluginMentions()
}

@androidx.compose.runtime.Composable
internal fun rememberMentionBitmap(item:Mention):android.graphics.Bitmap? {
    val app=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val bitmap=androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null,item.key) {
        value=withContext(Dispatchers.IO) {
            runCatching {
                val bytes=if(item.type=="plugin") Libraries.get(app).icon(item.id) else {
                    val directory=listOf("skills","builtin_skills").map { File(app.filesDir,it).canonicalFile }
                        .mapNotNull { base -> File(base,item.id).canonicalFile.takeIf { dir -> dir.parentFile==base && dir.isDirectory } }.firstOrNull()
                    directory?.let { dir -> File(dir,"icon.png").canonicalFile.takeIf { it.parentFile==dir && it.isFile && it.length() in 1..262144 }?.readBytes() }
                }
                if(bytes==null) return@runCatching null
                val opts=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
                if(opts.outWidth !in 1..1024 || opts.outHeight !in 1..1024) return@runCatching null
                opts.inJustDecodeBounds=false
                opts.inSampleSize=(maxOf(opts.outWidth,opts.outHeight)/72).coerceAtLeast(1)
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
            }.getOrNull()
        }
    }.value
    return bitmap
}

@androidx.compose.runtime.Composable
fun MentionIcon(item:Mention,modifier:androidx.compose.ui.Modifier) {
    val bitmap=rememberMentionBitmap(item)
    if(bitmap!=null) androidx.compose.foundation.Image(bitmap.asImageBitmap(),null,modifier)
}
