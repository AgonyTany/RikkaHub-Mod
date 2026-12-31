package me.rerere.mod

import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class LargeArchiveTest {
    @Test fun encryptedZip64RoundTrip() {
        val dir=Files.createTempDirectory("zip64-test").toFile()
        val archive=File(dir,"full.zip");val output=File(dir,"decoded")
        val length=(1L shl 32)+173L
        val password="only-for-zip64-fixture".toCharArray()
        val expected=MessageDigest.getInstance("SHA-256")
        val input=object:InputStream() {
            var remaining=length
            override fun read():Int=error("block reads only")
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                if(remaining==0L)return -1
                val n=minOf(len.toLong(),remaining).toInt()
                java.util.Arrays.fill(b,off,off+n,(remaining/1048576L).toByte())
                expected.update(b,off,n);remaining-=n;return n
            }
        }
        try {
            FullBackup.write(input,archive.outputStream(),password)
            ZipFile(archive).use {assertTrue(it.getEntry(FullBackup.ENTRY).size>4294967296L)}
            FullBackup.read(archive,output,password)
            assertEquals(length,output.length())
            val actual=MessageDigest.getInstance("SHA-256")
            output.inputStream().use { file ->
                val b=ByteArray(1024*1024)
                while(true){val n=file.read(b);if(n<0)break;actual.update(b,0,n)}
            }
            assertArrayEquals(expected.digest(),actual.digest())
        } finally {password.fill('0');dir.deleteRecursively()}
    }
}
