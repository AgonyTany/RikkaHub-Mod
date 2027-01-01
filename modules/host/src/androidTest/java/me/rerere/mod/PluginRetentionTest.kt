package me.rerere.mod

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.util.Collections
import java.util.IdentityHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

class PluginRetentionTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private val marker="/*retention-fixture:"
    private fun bundle(id:String,version:String="1.0.0"):ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            fun put(name:String,text:String) {
                zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()
            }
            put("plugin.json","""{"id":"$id","name":"$id","version":"$version","api":1,"category":"TOOL","permissions":["script.run"],"contributions":[{"key":"main","kind":"CHAT_TOOL","invocation":"LOAD"}]}""")
            put("scripts/main.js",marker+id+":"+"x".repeat(60*1024)+"*/x=>x")
        }
    }.toByteArray()

    // Deterministically count real, strongly reachable fixture source strings from the registry.
    // Only app-owned instance fields, maps/collections and arrays are traversed. No forced GC,
    // hidden platform fields, or inference about Android RSS/PSS/allocator overhead.
    private data class Retained(val strings:Int,val utf8Bytes:Int)
    private fun retained(registry:PluginRegistry):Retained {
        val seen=Collections.newSetFromMap(IdentityHashMap<Any,Boolean>())
        var count=0;var size=0
        fun visit(value:Any?) {
            if(value==null || !seen.add(value)) return
            when(value) {
                is String -> if(value.startsWith(marker)) {count++;size+=value.toByteArray().size}
                is Map<*,*> -> value.forEach { (key,item) -> visit(key);visit(item) }
                is Iterable<*> -> value.forEach(::visit)
                is Array<*> -> value.forEach(::visit)
                else -> {
                    var type:Class<*>?=value.javaClass
                    while(type!=null && type.name.startsWith("me.rerere.mod.")) {
                        if(type.isEnum) break
                        for(field in type.declaredFields) if(!Modifier.isStatic(field.modifiers)) {
                            field.isAccessible=true
                            visit(field.get(value))
                        }
                        type=type.superclass
                    }
                }
            }
        }
        visit(registry)
        return Retained(count,size)
    }
    private fun measure(reg:PluginRegistry,label:String)=retained(reg).also {
        Log.i("RikkaRetention","$label reachable_source_strings=${it.strings} fixture_utf8_bytes=${it.utf8Bytes}")
    }

    @Test fun disabledPackagesReleaseScriptPayloadsButKeepInstallation() = runBlocking<Unit> {
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"plugin-retention").toFile()
        val reg=PluginRegistry();val rt=ScriptRuntime(app,reg);val before=rt.permissions.snapshot()
        val lib=PluginLibrary(dir,reg,rt)
        try {
            rt.permissions.replace(Policy())
            val ids=listOf("retention.one","retention.two","retention.three","retention.four")
            ids.forEach { lib.install(bundle(it)) }
            val installed=measure(reg,"installed-disabled")
            val initial=lib.state.value.rows.associateBy {it.spec.id}
            val stored=initial.mapValues { (_,row)->File(dir,"packages/${row.version.hash}.zip").readBytes() }
            lib.toggle(ids.first(),true);lib.toggle(ids.last(),true)
            val enabled=measure(reg,"two-enabled")
            val active=reg.catalog().entries.single {it.owner==ids.first()}
            val other=reg.catalog().entries.single {it.owner==ids.last()}
            assertEquals(Outcome.Success("1"),rt.invoke(active,"1"))
            lib.toggle(ids.first(),false)
            val oneOff=measure(reg,"one-disabled")
            assertEquals(other,reg.catalog().entries.single())
            assertEquals(Outcome.Success("2"),rt.invoke(other,"2"))
            assertEquals(Outcome.Failure(Fault.INACTIVE),rt.invoke(active,"1"))
            lib.pause(true)
            val paused=measure(reg,"paused")
            assertTrue(reg.catalog().entries.isEmpty())
            lib.pause(false)
            val resumed=measure(reg,"resumed")
            assertEquals(ids.last(),reg.catalog().entries.single().owner)
            lib.toggle(ids.last(),false)
            val lastOff=measure(reg,"all-disabled")
            assertEquals(4,lib.state.value.rows.size)
            for(row in lib.state.value.rows) {
                assertEquals(initial.getValue(row.spec.id).subject,row.subject)
                assertArrayEquals(stored.getValue(row.spec.id),File(dir,"packages/${row.version.hash}.zip").readBytes())
                assertFalse(row.version.enabled)
            }
            // Reopening the same durable records must not rehydrate disabled code.
            val reopenedReg=PluginRegistry();val reopenedRuntime=ScriptRuntime(app,reopenedReg)
            try {
                val reopened=PluginLibrary(dir,reopenedReg,reopenedRuntime);reopened.load()
                val restarted=measure(reopenedReg,"reopened-disabled")
                reopened.toggle(ids.first(),true)
                val restartedOn=measure(reopenedReg,"reopened-enabled")
                assertEquals(initial.getValue(ids.first()).subject,reopened.state.value.rows.first().subject)
                assertEquals(Outcome.Success("3"),reopenedRuntime.invoke(reopenedReg.catalog().entries.single(),"3"))
                reopened.toggle(ids.first(),false)
                val restartedOff=measure(reopenedReg,"reopened-disabled-again")
                assertEquals(listOf(0,2,1,0,1,0,0,1,0),listOf(installed,enabled,oneOff,paused,resumed,lastOff,restarted,restartedOn,restartedOff).map {it.strings})
                assertEquals(0,lastOff.utf8Bytes)
                assertTrue(enabled.utf8Bytes>120*1024)
            } finally { reopenedReg.disableAll() }
        } finally {reg.disableAll();rt.permissions.replace(before);dir.deleteRecursively()}
    }

    @Test fun unavailableStoredPackageDoesNotBreakOtherRunningRegistration() = runBlocking<Unit> {
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"plugin-retention-missing").toFile()
        val reg=PluginRegistry();val rt=ScriptRuntime(app,reg);val before=rt.permissions.snapshot();val lib=PluginLibrary(dir,reg,rt)
        try {
            rt.permissions.replace(Policy())
            val first="retention.first";val second="retention.second"
            lib.install(bundle(first));lib.install(bundle(second));lib.toggle(first,true)
            val stable=reg.catalog().entries.single()
            val row=lib.state.value.rows.single {it.spec.id==second}
            val path=File(dir,"packages/${row.version.hash}.zip");val bytes=path.readBytes()
            val index=File(dir,"index.json").readBytes()
            assertTrue(path.delete())
            try {
                assertTrue("Unavailable installed package must not start",runCatching {lib.toggle(second,true)}.isFailure)
                assertEquals(stable,reg.catalog().entries.single())
                assertArrayEquals(index,File(dir,"index.json").readBytes())
                assertFalse(lib.state.value.rows.single {it.spec.id==second}.version.enabled)
                assertEquals(Outcome.Success("4"),rt.invoke(stable,"4"))
            } finally { path.writeBytes(bytes) }
            lib.toggle(second,true)
            assertEquals(row.subject,lib.state.value.rows.single {it.spec.id==second}.subject)
            assertEquals(Outcome.Success("5"),rt.invoke(reg.catalog().entries.single {it.owner==second},"5"))
            assertEquals(stable,reg.catalog().entries.single {it.owner==first})
        } finally {reg.disableAll();rt.permissions.replace(before);dir.deleteRecursively()}
    }

    @Test fun updatedAndRolledBackPackagesStayColdUntilEnabled() = runBlocking<Unit> {
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"plugin-retention-versions").toFile()
        val reg=PluginRegistry();val rt=ScriptRuntime(app,reg);val before=rt.permissions.snapshot();val lib=PluginLibrary(dir,reg,rt)
        try {
            rt.permissions.replace(Policy())
            val id="retention.version"
            val original=bundle(id);val update=bundle(id,"2.0.0")
            lib.install(original)
            val old=lib.state.value.rows.single()
            val choices=Policy(plugins=mapOf(old.subject.key to Rule(choices=mapOf(Access.RUN.key to Choice.DENY))))
            rt.permissions.replace(choices)
            lib.toggle(id,true)
            val first=reg.catalog().entries.single()
            assertEquals(Outcome.Failure(Fault.DENIED),rt.invoke(first,"1"))
            lib.install(update,updateOf=id)
            val changed=lib.state.value.rows.single()
            val afterUpdate=measure(reg,"updated-disabled")
            assertNotEquals(old.subject,changed.subject)
            assertEquals(old.version.hash,changed.version.previous)
            assertFalse(changed.version.enabled)
            assertEquals(Outcome.Failure(Fault.INACTIVE),rt.invoke(first,"1"))
            lib.toggle(id,true)
            val second=reg.catalog().entries.single()
            assertEquals(Outcome.Success("2"),rt.invoke(second,"2"))
            lib.rollback(id)
            val restored=lib.state.value.rows.single()
            val afterRollback=measure(reg,"rollback-disabled")
            assertEquals(old.subject,restored.subject)
            assertEquals(changed.version.hash,restored.version.previous)
            assertArrayEquals(original,File(dir,"packages/${restored.version.hash}.zip").readBytes())
            assertArrayEquals(update,File(dir,"packages/${changed.version.hash}.zip").readBytes())
            assertFalse(restored.version.enabled)
            lib.toggle(id,true)
            assertEquals(Outcome.Failure(Fault.DENIED),rt.invoke(reg.catalog().entries.single(),"3"))
            assertEquals(choices,rt.permissions.snapshot())
            assertEquals(Outcome.Failure(Fault.INACTIVE),rt.invoke(second,"2"))
            lib.remove(id)
            val afterRemove=measure(reg,"removed")
            assertTrue(lib.state.value.rows.isEmpty());assertTrue(reg.catalog().entries.isEmpty())
            assertTrue(File(dir,"packages").listFiles().orEmpty().isEmpty())
            assertEquals(listOf(0,0,0),listOf(afterUpdate,afterRollback,afterRemove).map {it.strings})
        } finally {reg.disableAll();rt.permissions.replace(before);dir.deleteRecursively()}
    }
}
