package me.rerere.mod

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import me.rerere.mod.plugins.Kind

class CompatTest {
    private val skill = "---\nname: hello\ndescription: A sample skill\n---\nReturn a friendly greeting."
    private fun archive(vararg entries: Pair<String,String>):ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (path,text) ->
                zip.putNextEntry(ZipEntry(path));zip.write(text.toByteArray());zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
    private fun check(bytes:ByteArray, family:String) {
        val converted=CompatiblePackage.convert(bytes)
        val info=PluginPackage.read(converted)
        assertTrue(info.spec.id.startsWith("compat.$family."))
        assertEquals(listOf("script.run"),info.spec.permissions)
        assertEquals(Kind.SKILL,info.spec.contributions.single().kind)
        assertTrue(info.handlers.values.single().contains("Return a friendly greeting."))
    }
    @Test fun codexPortableAndLegacyAlias() {
        check(archive("plugin.json" to """{"${'$'}schema":"https://agent-plugins.org/schemas/1.0.0/plugin.schema.json","name":"hello","version":"1.0.0"}""","skills/hello/SKILL.md" to skill),"codex")
        check(archive(".codex-plugin/plugin.json" to """{"name":"hello","version":"1.0.0","skills":"./custom"}""","custom/hello/SKILL.md" to skill),"codex")
    }
    @Test fun claudeDefaultSkillDirectory() {
        check(archive(".claude-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}""","skills/hello/SKILL.md" to skill),"claude")
    }
    @Test fun dshStaticDirectoryAndFlatSkill() {
        check(archive("package.json" to """{"name":"hello","version":"1.0.0"}""",".dsh/skills/hello/SKILL.md" to skill),"dsh")
        check(archive("package.json" to """{"name":"hello","version":"1.0.0"}""",".dsh/skills/hello.md" to skill),"dsh")
    }
    @Test fun importedVersionIdentityAndLiteralEscaping() {
        val manifest=".codex-plugin/plugin.json"
        fun convert(version:String,body:String):ByteArray=CompatiblePackage.convert(archive(
            manifest to """{"name":"hello","version":"$version"}""","skills/hello/SKILL.md" to body
        ))
        val first=convert("1.0.0",skill)
        val second=convert("2.0.0",skill+"\nA quoted \"instruction\" and backslash \\.")
        val old=PluginPackage.read(first);val next=PluginPackage.read(second)
        assertEquals(old.spec.id,next.spec.id)
        assertNotEquals(first.digest(),second.digest())
        assertNotEquals(old.handlers,next.handlers)
        assertArrayEquals(first,convert("1.0.0",skill))
    }

    @Test fun reservedCompatibilityNamespaceCannotRunForeignJavaScript() {
        val bytes=CompatiblePackage.convert(archive(".codex-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}""","skills/hello/SKILL.md" to skill))
        val info=PluginPackage.read(bytes)
        assertThrows(IllegalArgumentException::class.java) {
            PluginPackage.read(archive("plugin.json" to info.source,"scripts/skill-hello.js" to "x => x"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginPackage.read(archive("plugin.json" to info.source,"scripts/skill-hello.js" to info.handlers.values.single(),"workspace/run.txt" to "not allowed"))
        }
    }

    @Test fun reservedNameAndSkillKeyMustMatchConverterLimits() {
        val bytes=CompatiblePackage.convert(archive(".codex-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}""","skills/hello/SKILL.md" to skill))
        val info=PluginPackage.read(bytes)
        val invalidName="fixture\uE000"
        val badName=info.spec.copy(name=invalidName,id="compat.codex.p"+invalidName.toByteArray().digest().take(48))
        val badKey=info.spec.copy(contributions=listOf(info.spec.contributions.single().copy(key="skill-"+"a".repeat(65))))
        for(bad in listOf(badName,badKey)) {
            val key=bad.contributions.single().key
            val raw=kotlinx.serialization.json.Json.encodeToString(me.rerere.mod.plugins.PluginManifest.serializer(),bad)
            assertThrows(IllegalArgumentException::class.java) {
                PluginPackage.read(archive("plugin.json" to raw,"scripts/$key.js" to info.handlers.values.single()))
            }
        }
    }

    @Test fun onlyRecognizedExternalFormatsUseCompatibilityWarning() {
        assertThrows(CompatiblePackage.Unrecognized::class.java) {
            CompatiblePackage.convert(archive("plugin.json" to """{"id":"broken"}"""))
        }
        assertThrows(CompatiblePackage.Unrecognized::class.java) {
            CompatiblePackage.convert(archive("package.json" to """{"name":"ordinary-npm","version":"1.0.0"}"""))
        }
        assertThrows(CompatiblePackage.Unsupported::class.java) {
            CompatiblePackage.convert(archive(".claude-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}""",
                "skills/hello/SKILL.md" to skill,".mcp.json" to "{}"))
        }
    }

    @Test fun rejectUnsupportedBehaviorBeforeInstallation() {
        val manifest=".claude-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}"""
        val source="skills/hello/SKILL.md" to skill
        for (entries in listOf(
            arrayOf(manifest,source,"hooks/hooks.json" to "{}"),
            arrayOf(manifest,source,".mcp.json" to "{}"),
            arrayOf(manifest,source,"agents/hello.md" to skill),
            arrayOf(manifest,source,"../unsafe" to "no"),
            arrayOf(manifest,source,"SKILLS/HELLO/SKILL.md" to skill),
            arrayOf(".claude-plugin/plugin.json" to """{"name":"hello","name":"other","version":"1.0.0"}""",source),
            arrayOf(manifest,source,".codex-plugin/plugin.json" to """{"name":"hello","version":"1.0.0"}"""),
            arrayOf(manifest,"skills/hello/SKILL.md" to skill.replace("description: A sample skill","description: A sample skill\nuser-invocable: false")),
            arrayOf("package.json" to """{"name":"hello","version":"1.0.0","dsh":{"bundle":{"patch":"./plugin.yml"}}}""","lib/index.js" to "module.exports = {}")
        )) assertThrows(IllegalArgumentException::class.java){CompatiblePackage.convert(archive(*entries))}
    }
}
