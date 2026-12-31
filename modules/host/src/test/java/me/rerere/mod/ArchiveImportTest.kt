package me.rerere.mod

import java.io.*
import java.nio.file.Files
import java.util.zip.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ArchiveImportTest {
    private fun zip(vararg paths:String):ByteArray {
        val data=ByteArrayOutputStream()
        ZipOutputStream(data).use { out ->
            for (name in paths) { out.putNextEntry(ZipEntry(name));out.write(1);out.closeEntry() }
        }
        return data.toByteArray()
    }
    @Test fun recoveryAndOrdinaryAgree()=runBlocking {
        val dir=Files.createTempDirectory("mod-import-test").toFile()
        val key="test-only-recovery".toCharArray()
        try {
            val file=File(dir,"test.zip")
            file.writeBytes(zip("settings.json"));assertEquals(ArchiveImport.Format.ORIGINAL,ArchiveImport.inspect(file))
            file.writeBytes(zip("settings.json",SshSnapshot.ENTRY));assertEquals(ArchiveImport.Format.SSH,ArchiveImport.inspect(file))
            val data=zip("settings.json","local-v1/format","rikka_hub.db")
            file.writeBytes(data);assertTrue(runCatching {ArchiveImport.inspect(file)}.isFailure)
            FullBackup.write(data.inputStream(),file.outputStream(),key)
            val kind=ArchiveImport.inspect(file);assertEquals(ArchiveImport.Format.FULL,kind)
            var calls=0
            val wrong=runCatching {ArchiveImport.stage(file,dir,kind,"wrong-archive-key".toCharArray()){_,_->calls++}}
            assertTrue(wrong.isFailure);assertEquals(0,calls)
            val failure=runCatching {ArchiveImport.stage(file,dir,kind,key){raw,full->
                assertTrue(full);assertArrayEquals(data,raw.readBytes());calls++;throw IOException("test")
            }}
            assertTrue(failure.exceptionOrNull() is IOException);assertEquals(1,calls)
            assertEquals(listOf("test.zip"),dir.list()!!.toList())
            ArchiveImport.stage(file,dir,kind,key){raw,full->assertTrue(full);assertArrayEquals(data,raw.readBytes());calls++}
            assertEquals(2,calls);assertEquals(listOf("test.zip"),dir.list()!!.toList())
        } finally {dir.deleteRecursively()}
    }
}
