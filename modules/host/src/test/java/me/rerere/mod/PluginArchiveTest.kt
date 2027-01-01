package me.rerere.mod

import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
import java.util.zip.*
import kotlinx.serialization.json.*

class PluginArchiveTest {
    private fun ZipOutputStream.entry(name:String,data:ByteArray) { putNextEntry(ZipEntry(name));write(data);closeEntry() }
    @Test fun includesToggleAndPreviousButNotGrants() {
        val dir=Files.createTempDirectory("archive").toFile()
        try {
            val files=File(dir,"files");val packages=File(files,"plugins/packages");packages.mkdirs()
            File(files,"plugin-permissions-v1.json").writeText("DO NOT RESTORE")
            fun bundle(v:Int):String {
                val raw=ByteArrayOutputStream()
                ZipOutputStream(raw).use { zip ->
                    zip.entry("plugin.json","""{"id":"fixture","name":"Fixture","api":1,"version":"1.0.$v","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"run","kind":"CHAT_TOOL","invocation":"LOAD"}]}""".toByteArray())
                    zip.entry("scripts/run.js","x=>x".toByteArray())
                }
                val bytes=raw.toByteArray();val digest=bytes.digest();File(packages,"$digest.zip").writeBytes(bytes);return digest
            }
            val a=bundle(1);val b=bundle(2)
            File(files,"plugins/index.json").writeText("""{"schema":1,"paused":false,"items":[{"id":"fixture","enabled":true,"hash":"$b","previous":"$a"}]}""")
            val archive=File(dir,"backup.zip")
            ZipOutputStream(archive.outputStream()).use { PluginArchive.export(files,it) }
            val target=File(dir,"staging")
            ZipFile(archive).use { zip ->assertEquals(3,zip.size());assertEquals(3,PluginArchive.stage(zip,target)) }
            val result=Json.parseToJsonElement(File(target,"plugins/index.json").readText()).jsonObject
            assertTrue(result.getValue("paused").jsonPrimitive.boolean)
            assertTrue(result.getValue("items").jsonArray.single().jsonObject.getValue("enabled").jsonPrimitive.boolean)
            for (d in listOf(a,b)) assertEquals(d,File(target,"plugins/packages/$d.zip").readBytes().digest())
            File(packages,"$b.zip").writeText("bad")
            assertTrue(runCatching { ZipOutputStream(ByteArrayOutputStream()).use { PluginArchive.export(files,it) } }.isFailure)
        } finally {dir.deleteRecursively()}
    }
    @Test fun legacyAndUnknownPath() {
        val dir=Files.createTempDirectory("archive").toFile()
        try {
            val f=File(dir,"backup.zip")
            ZipOutputStream(f.outputStream()).use {it.entry("settings.json",byteArrayOf())}
            ZipFile(f).use { assertEquals(0,PluginArchive.stage(it,dir)) }
            ZipOutputStream(f.outputStream()).use {it.entry("plugins/../escape",byteArrayOf())}
            ZipFile(f).use { zip->assertTrue(runCatching { PluginArchive.stage(zip,dir) }.isFailure) }
            assertFalse(File(dir,"escape").exists())
        } finally {dir.deleteRecursively()}
    }

    @Test fun quarantinedHistoryDoesNotPreventOrdinaryBackup() {
        val dir=Files.createTempDirectory("archived-quarantine").toFile()
        try {
            val files=File(dir,"files");val packages=File(files,"plugins/packages");packages.mkdirs()
            fun bundle(v:Int):String {
                val raw=ByteArrayOutputStream()
                ZipOutputStream(raw).use { zip ->
                    zip.entry("plugin.json","""{"id":"fixture","name":"Fixture","api":1,"version":"1.0.$v","category":"TOOL","permissions":["script.run"],"contributions":[{"key":"run","kind":"CHAT_TOOL","invocation":"LOAD"}]}""".toByteArray())
                    zip.entry("scripts/run.js","x=>x".toByteArray())
                }
                val bytes=raw.toByteArray();val hash=bytes.digest()
                File(packages,"$hash.zip").writeBytes(bytes);return hash
            }
            val current=bundle(3);val previous=bundle(2);val retained=bundle(1);val missing="e".repeat(64)
            fun row(hash:String,quarantined:Boolean=false)=buildJsonObject {
                put("id","fixture");put("hash",hash);put("enabled",!quarantined)
                if(quarantined) put("quarantined",true) else put("previous",previous)
            }
            val items=JsonArray(listOf(row(current),row(retained,true),row(missing,true)))
            val original=buildJsonObject {put("schema",1);put("paused",false);put("items",items)}
            File(files,"plugins/index.json").writeText(original.toString())
            val archive=File(dir,"backup.zip")
            ZipOutputStream(archive.outputStream()).use { PluginArchive.export(files,it) }
            val target=File(dir,"staged")
            ZipFile(archive).use { zip ->
                assertEquals(setOf("plugins/index.json","plugins/packages/$current.zip","plugins/packages/$previous.zip","plugins/packages/$retained.zip"),zip.entries().asSequence().map{it.name}.toSet())
                assertEquals(4,PluginArchive.stage(zip,target))
            }
            val restored=Json.parseToJsonElement(File(target,"plugins/index.json").readText()).jsonObject
            assertTrue(restored.getValue("paused").jsonPrimitive.boolean)
            assertEquals(items,restored.getValue("items"))
            assertFalse(File(target,"plugins/packages/$missing.zip").exists())
            for (hash in listOf(current,previous,retained)) assertEquals(hash,File(target,"plugins/packages/$hash.zip").readBytes().digest())
        } finally {dir.deleteRecursively()}
    }

    @Test fun completeEmptyPluginsAreExplicitAndLegacyOrdinaryOmissionRemainsAbsent() {
        val dir=Files.createTempDirectory("empty-plugin-backup").toFile()
        try {
            val source=File(dir,"empty-files").apply{mkdirs()}
            val zip=File(dir,"empty.zip")
            ZipOutputStream(zip.outputStream()).use{PluginArchive.export(source,it,complete=true)}
            val explicit=File(dir,"explicit")
            ZipFile(zip).use {
                assertNotNull(it.getEntry("plugins/index.json"))
                assertEquals(1,PluginArchive.stage(it,explicit,complete=true))
            }
            val root=Json.parseToJsonElement(File(explicit,"plugins/index.json").readText()).jsonObject
            assertTrue(root.getValue("paused").jsonPrimitive.boolean)
            assertTrue(root.getValue("items").jsonArray.isEmpty())
            ZipOutputStream(zip.outputStream()).use{it.entry("settings.json","{}".toByteArray())}
            val legacy=File(dir,"legacy");val oldFull=File(dir,"old-full")
            ZipFile(zip).use {
                assertEquals(0,PluginArchive.stage(it,legacy))
                assertFalse(File(legacy,"plugins").exists())
                assertEquals(1,PluginArchive.stage(it,oldFull,complete=true))
                assertTrue(Json.parseToJsonElement(File(oldFull,"plugins/index.json").readText()).jsonObject.getValue("paused").jsonPrimitive.boolean)
            }
        } finally {dir.deleteRecursively()}
    }
}
