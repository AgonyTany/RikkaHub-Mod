package me.rerere.mod

import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.zip.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FullDeviceTest {
    @Test fun androidWorkspaceRoundTrip() = runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val root=Files.createTempDirectory(app.cacheDir.toPath(),"mod-restore").toFile()
        val key="fake-backup-secret".toCharArray()
        try {
            val source=File(root,"in");val inner=File(root,"inner.zip");val archive=File(root,"final.zip")
            val temp=File(root,"temp.zip");val stage=File(root,"stage")
            val bin=File(source,"test/linux/usr/bin");check(bin.mkdirs())
            File(bin,"hello").apply {writeText("fixture");Os.chmod(path,448)}
            Os.symlink("usr/bin",File(source,"test/linux/bin").path)
            File(source,"test/files/.env-test").apply {parentFile!!.mkdirs();writeText("fixture-data")}
            ZipOutputStream(inner.outputStream()).use {WorkspaceArchive.export(source,setOf("test"),it)}
            inner.inputStream().use {FullBackup.write(it,archive.outputStream(),key)}
            FullBackup.read(archive,temp,key)
            ZipFile(temp).use {WorkspaceArchive.stage(it,stage)}
            assertEquals("fixture-data",File(stage,"test/files/.env-test").readText())
            assertEquals("usr/bin",Os.readlink(File(stage,"test/linux/bin").path))
            assertEquals(448,Os.stat(File(stage,"test/linux/bin/hello").path).st_mode and 511)
            assertEquals("fixture",File(stage,"test/linux/bin/hello").readText())
        } finally {key.fill('0');WorkspaceArchive.discard(root)}
    }
}
