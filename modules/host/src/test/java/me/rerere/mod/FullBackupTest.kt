package me.rerere.mod

import java.io.*
import java.nio.file.Files
import java.util.zip.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FullBackupTest {
    private val password="only-a-test-fixture".toCharArray()
    private fun temporary(block:suspend (File)->Unit) = runBlocking {
        val dir=Files.createTempDirectory("mod-fixture").toFile()
        try { block(dir) } finally { WorkspaceArchive.discard(dir) }
    }
    @Test fun encryptedMultiBlock() = temporary { dir ->
        val archive=File(dir,"protected.zip");val plain=File(dir,"out")
        val data=ByteArray(2234567) { (it%239).toByte() }
        FullBackup.write(data.inputStream(),archive.outputStream(),password)
        assertTrue(FullBackup.isFull(archive));FullBackup.read(archive,plain,password)
        assertArrayEquals(data,plain.readBytes())
        assertTrue(runCatching { FullBackup.read(archive,plain,password) }.isFailure)
        assertArrayEquals(data,plain.readBytes())
    }
    @Test fun rejectBadKeyTamperingAndTruncation() = temporary { dir ->
        val original=File(dir,"origin");val temp=File(dir,"tmp")
        FullBackup.write(ByteArray(8192).inputStream(),original.outputStream(),password)
        assertTrue(runCatching {FullBackup.read(original,temp,"incorrect-password".toCharArray())}.isFailure);assertFalse(temp.exists())
        val records=ZipFile(original).use {it.getInputStream(it.getEntry(FullBackup.ENTRY)).readBytes()}
        for(data in listOf(records.copyOf(records.size-20),records.copyOf().also { it[52]=(it[52].toInt() xor 1).toByte() },records+byteArrayOf(1))) {
            val bad=File(dir,"bad.zip"); ZipOutputStream(bad.outputStream()).use { it.putNextEntry(ZipEntry(FullBackup.ENTRY));it.write(data);it.closeEntry() }
            assertTrue(runCatching {FullBackup.read(bad,temp,password)}.isFailure);assertFalse(temp.exists())
        }
    }
    @Test fun cancelledDecryptCleansTemporary() = temporary { dir ->
        val file=File(dir,"zip");val out=File(dir,"temp")
        FullBackup.write(ByteArray(1100000).inputStream(),file.outputStream(),password)
        val err=runCatching {FullBackup.read(file,out,password) { throw CancellationException("fixture") }}.exceptionOrNull()
        assertTrue(err is CancellationException);assertFalse(out.exists())
    }
    @Test fun treeRoundTrip() = temporary { dir ->
        val source=File(dir,"source");val archive=File(dir,"source.zip");val stage=File(dir,"stage")
        for (name in listOf("one/linux/usr/bin","one/linux/storage/emulated/0","one/files/empty","two/files","remote/files")) File(source,name).mkdirs()
        File(source,"one/linux/storage/emulated/0/skip").writeText("exclude")
        File(source,"one/linux/usr/bin/example").apply { writeText("a");setExecutable(true) }
        File(source,"two/files/笔记").writeText("中文")
        Files.createSymbolicLink(File(source,"one/linux/bin").toPath(),java.nio.file.Paths.get("usr/bin"))
        ZipOutputStream(archive.outputStream()).use { WorkspaceArchive.export(source,setOf("one","two"),it) }
        ZipFile(archive).use {WorkspaceArchive.stage(it,stage)}
        assertTrue(File(stage,"one/linux/bin/example").canExecute())
        assertTrue(Files.isSymbolicLink(File(stage,"one/linux/bin").toPath()))
        assertTrue(File(stage,"one/files/empty").isDirectory);assertEquals("中文",File(stage,"two/files/笔记").readText())
        assertFalse(File(stage,"one/linux/storage").exists());assertFalse(File(stage,"remote").exists())
    }
    @Test fun maliciousLinksNeverEscapeStaging() = temporary { dir ->
        val sentinel=File(dir,"sentinel");sentinel.writeText("unchanged")
        listOf("f/420/a/files/../../../sentinel","l/0/a/files/escape","f/420/a/linux/proc/skip").forEachIndexed { i, name ->
            val archive=File(dir,"bad.zip"); val target=File(dir,"stage$i")
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("local-v1/format"));zip.write(1);zip.closeEntry()
                zip.putNextEntry(ZipEntry("local-v1/$name"));zip.write("../../../sentinel".toByteArray());zip.closeEntry()
            }
            assertTrue(runCatching { ZipFile(archive).use {WorkspaceArchive.stage(it,target)} }.isFailure)
            assertEquals("unchanged",sentinel.readText())
        }
    }
}
