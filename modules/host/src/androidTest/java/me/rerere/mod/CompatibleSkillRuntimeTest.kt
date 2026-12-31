package me.rerere.mod

import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import me.rerere.mod.plugins.PluginRegistry
import me.rerere.mod.runtime.ScriptRuntime
import org.junit.Assert.*
import org.junit.Test

class CompatibleSkillRuntimeTest {
    private fun pack(family:String,version:String,body:String):ByteArray {
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun put(name:String,content:String) {
                zip.putNextEntry(ZipEntry(name));zip.write(content.toByteArray());zip.closeEntry()
            }
            val m="""{"name":"fixture","version":"$version"}"""
            when(family) {
                "codex"->put(".codex-plugin/plugin.json",m)
                "claude"->put(".claude-plugin/plugin.json",m)
                else->put("package.json",m)
            }
            val root=if(family=="dsh") ".dsh/skills" else "skills"
            put("$root/greeting/SKILL.md","---\nname: greeting\ndescription: Greeting fixture\n---\n$body")
        }
        return CompatiblePackage.convert(output.toByteArray())
    }

    @Test fun importedStaticSkillsRunAndRemainReversible() = runBlocking<Unit> {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"compat-run").toFile()
        val registry=PluginRegistry()
        val runtime=ScriptRuntime(app,registry)
        val lib=PluginLibrary(File(dir,"plugins"),registry,runtime)
        try {
            suspend fun read(id:String)=CompatibleSkills.load(id,registry::catalog) { runtime.invoke(it,"{}") }
            for(family in listOf("codex","claude","dsh")) {
                val body="$family: 你好，quoted text \"ok\"."
                val original=pack(family,"1.0.0",body)
                val spec=PluginPackage.read(original).spec
                lib.install(original)
                val row=lib.state.value.rows.single()
                assertFalse(row.version.enabled)
                assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
                lib.toggle(spec.id,true)
                val ref=CompatibleSkills.mentions(registry.catalog()).single().id
                assertTrue(registry.catalog().chatTools().isEmpty())
                assertEquals(body,read(ref))
                lib.toggle(spec.id,false)
                assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
                assertTrue(runCatching {read(ref)}.isFailure)
                lib.toggle(spec.id,true)
                val changed="Second revision"
                lib.install(pack(family,"2.0.0",changed),updateOf=spec.id)
                assertFalse(lib.state.value.rows.single().version.enabled)
                assertNotEquals(row.subject,lib.state.value.rows.single().subject)
                lib.toggle(spec.id,true)
                assertEquals(changed,read(ref))
                // A backup/restored library remains paused and retains the older version.
                val backup=File(dir,"$family.zip")
                ZipOutputStream(backup.outputStream()).use {PluginArchive.export(dir,it)}
                val stage=File(dir,"$family-restore").apply{mkdirs()}
                ZipFile(backup).use {PluginArchive.stage(it,stage)}
                val restoredRegistry=PluginRegistry()
                val restoredRuntime=ScriptRuntime(app,restoredRegistry)
                val restored=PluginLibrary(File(stage,"plugins"),restoredRegistry,restoredRuntime)
                try {
                    restored.load()
                    assertTrue(restored.state.value.paused)
                    assertTrue(CompatibleSkills.mentions(restoredRegistry.catalog()).isEmpty())
                    restored.rollback(spec.id)
                    restored.pause(false)
                    restored.toggle(spec.id,true)
                    val restoredRef=CompatibleSkills.mentions(restoredRegistry.catalog()).single().id
                    assertEquals(body,CompatibleSkills.load(restoredRef,restoredRegistry::catalog) { restoredRuntime.invoke(it,"{}") })
                } finally {restoredRegistry.disableAll()}
                lib.rollback(spec.id)
                lib.toggle(spec.id,true)
                assertEquals(body,read(ref))
                lib.remove(spec.id)
                assertTrue(CompatibleSkills.mentions(registry.catalog()).isEmpty())
            }
        } finally {registry.disableAll();dir.deleteRecursively()}
    }
}
