package me.rerere.mod

import java.io.*
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.zip.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Normal synthetic archive fixtures; only temporary files and data. */
class BackupArchiveIntegrityTest {
    private val password="backup-integrity-fixture".toCharArray()
    private fun temporary(block:suspend (File)->Unit)=runBlocking {
        val dir=Files.createTempDirectory("backup-integrity").toFile()
        try {block(dir)} finally { WorkspaceArchive.discard(dir) }
    }
    private fun archive(file:File,vararg rows:Pair<String,ByteArray>) {
        ZipOutputStream(file.outputStream()).use {zip ->
            for((name,data) in rows) {zip.putNextEntry(ZipEntry(name));zip.write(data);zip.closeEntry()}
        }
    }
    // Simulate an ordinary damaged checksum field while leaving the archived bytes untouched.
    private fun damageRecordedChecksum(archive:File,name:String) {
        RandomAccessFile(archive,"rw").use { f ->
            fun intLE()=Integer.reverseBytes(f.readInt()).toLong() and 0xffffffffL
            fun shortLE()=java.lang.Short.reverseBytes(f.readShort()).toInt() and 0xffff
            f.seek(f.length()-22);assertEquals(0x06054b50L,intLE())
            f.seek(f.length()-6);var offset=intLE()
            while(offset<f.length()-22) {
                f.seek(offset);assertEquals(0x02014b50L,intLE())
                f.seek(offset+28);val n=shortLE();val extra=shortLE();val comment=shortLE()
                f.seek(offset+46);val actual=ByteArray(n).also { f.readFully(it) }.decodeToString()
                if(actual==name) {
                    f.seek(offset+16);val original=f.readInt()
                    f.seek(offset+16);f.writeInt(original xor 1);return
                }
                offset+=46+n+extra+comment
            }
            error("Fixture entry missing")
        }
    }
    @Test fun workspaceChecksumDamageIsRejectedForAllStoredKinds()=temporary { dir ->
        val file="local-v1/f/420/one/files/note.txt"
        val link="local-v1/l/0/one/files/link"
        val marker="local-v1/format"
        for((i,name) in listOf(file,link,marker).withIndex()) {
            val zip=File(dir,"archive-$i.zip")
            archive(zip,marker to byteArrayOf(1), file to "ordinary note".toByteArray(),link to "note.txt".toByteArray())
            damageRecordedChecksum(zip,name)
            assertTrue("Damaged checksum for $name must reject restore",runCatching {
                ZipFile(zip).use{WorkspaceArchive.stage(it,File(dir,"staged-$i"))}
            }.isFailure)
        }
    }
    @Test fun authenticatedFullArchiveAlsoChecksZipChecksum()=temporary { dir ->
        val zip=File(dir,"encrypted.zip")
        FullBackup.write("synthetic backup".byteInputStream(),zip.outputStream(),password)
        damageRecordedChecksum(zip,FullBackup.ENTRY)
        val out=File(dir,"restored.zip")
        assertTrue(runCatching{FullBackup.read(zip,out,password)}.isFailure)
        assertFalse(out.exists())
    }
    @Test fun pluginIndexAndPortableEnvelopeVerifyZipChecksum()=temporary { dir ->
        val plugin=File(dir,"plugins.zip")
        archive(plugin,"plugins/index.json" to """{"schema":1,"paused":true,"items":[]}""".toByteArray())
        damageRecordedChecksum(plugin,"plugins/index.json")
        assertTrue(runCatching { ZipFile(plugin).use{PluginArchive.stage(it,File(dir,"plugins-target"))} }.isFailure)

        val db=File(dir,"snapshot");db.writeText("synthetic snapshot")
        val digest=MessageDigest.getInstance("SHA-256").digest(db.readBytes())
        val envelope=SshTransfer.seal(mapOf("one" to """{"host":"example.invalid"}"""),password,digest){it}
        val zip=File(dir,"portable.zip");archive(zip,SshSnapshot.ENTRY to envelope)
        damageRecordedChecksum(zip,SshSnapshot.ENTRY)
        assertTrue(runCatching { SshSnapshot.unlock(db,zip,password){it} }.isFailure)
    }
    @Test fun unsupportedOrdinaryLinkIsRejectedBeforeExportingUnrestorableArchive()=temporary { dir ->
        val base=File(dir,"workspaces");val files=File(base,"one/files");files.mkdirs()
        val elsewhere=File(base,"outside-note");elsewhere.writeText("synthetic note")
        // A normal relative link outside the selected workspace is not part of
        // its archived files. Both addresses remain in this isolated fixture.
        Files.createSymbolicLink(File(files,"linked-note").toPath(),Paths.get("../../outside-note"))
        val zip=File(dir,"workspace.zip")
        assertTrue(runCatching { ZipOutputStream(zip.outputStream()).use{WorkspaceArchive.export(base,setOf("one"),it)} }.isFailure)
        assertEquals("synthetic note",elsewhere.readText())
    }
    @Test fun supportedWorkspaceAndLinuxLinksRoundTripUnchanged()=temporary { dir ->
        val base=File(dir,"workspaces");val files=File(base,"one/files");val linux=File(base,"one/linux")
        files.mkdirs();linux.mkdirs()
        File(files,"note.txt").writeText("normal note")
        Files.createSymbolicLink(File(files,"link").toPath(),Paths.get("note.txt"))
        Files.createSymbolicLink(File(linux,"bin").toPath(),Paths.get("usr/bin"))
        Files.createSymbolicLink(File(linux,"absolute").toPath(),Paths.get("/usr/share"))
        val zip=File(dir,"workspace.zip")
        ZipOutputStream(zip.outputStream()).use{WorkspaceArchive.export(base,setOf("one"),it)}
        val restored=File(dir,"restored")
        ZipFile(zip).use{WorkspaceArchive.stage(it,restored)}
        for(name in listOf("files/link","linux/bin","linux/absolute"))
            assertEquals(Files.readSymbolicLink(File(base,"one/$name").toPath()),Files.readSymbolicLink(File(restored,"one/$name").toPath()))
        assertEquals("normal note",File(restored,"one/files/link").readText())
    }
    @Test fun stagingRejectsFormatMismatchBeforePassingArchiveToRestore()=temporary { dir ->
        val plain=File(dir,"inner.zip")
        archive(plain,"settings.json" to "{}".toByteArray(),"local-v1/format" to byteArrayOf(1),"rikka_hub.db" to byteArrayOf(1))
        var calls=0
        assertTrue(runCatching { ArchiveImport.stage(plain,dir,ArchiveImport.Format.ORIGINAL,null){_,_->calls++} }.isFailure)
        assertEquals(0,calls)
        val portable=File(dir,"incomplete-portable.zip")
        archive(portable,"settings.json" to "{}".toByteArray(),SshSnapshot.ENTRY to ByteArray(44))
        assertTrue(runCatching { ArchiveImport.stage(portable,dir,ArchiveImport.Format.SSH,password){_,_->calls++} }.isFailure)
        assertEquals(0,calls)
    }
    @Test fun decryptedFullArchiveUsesPrivateTemporaryDirectoryAndCleansIt()=temporary { dir ->
        val plain=File(dir,"inner.zip")
        archive(plain,"settings.json" to "{}".toByteArray(),"local-v1/format" to byteArrayOf(1),"rikka_hub.db" to byteArrayOf(1))
        val outer=File(dir,"full.zip")
        plain.inputStream().use{FullBackup.write(it,outer.outputStream(),password)}
        ArchiveImport.stage(outer,dir,ArchiveImport.Format.FULL,password){staged,full ->
            assertTrue(full);assertTrue(staged.parentFile!!.name.startsWith("rikka-full-restore-"))
            assertEquals(dir.canonicalFile,staged.parentFile!!.parentFile!!.canonicalFile)
            assertArrayEquals(plain.readBytes(),staged.readBytes())
        }
        assertEquals(setOf("inner.zip","full.zip"),dir.list()!!.toSet())
    }
    @Test fun abandonedFullPlaintextCleanupPreservesOtherCacheFiles()=temporary { dir ->
        val abandoned=File(dir,"rikka-full-restore-12345");abandoned.mkdir()
        File(abandoned,"archive.zip").writeText("synthetic interrupted import")
        val legacy=File(dir,"restore-12345678-1234-1234-1234-123456789012.zip");legacy.writeText("old temporary import")
        val kept=File(dir,"unrelated.zip");kept.writeText("normal cache file")
        val link=File(dir,"rikka-full-restore-67890")
        Files.createSymbolicLink(link.toPath(),kept.toPath())
        ArchiveImport.cleanupAbandoned(dir)
        assertFalse(abandoned.exists());assertFalse(legacy.exists())
        assertFalse(Files.exists(link.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertEquals("normal cache file",kept.readText())
    }
    @Test fun sharedRestoreFormatGateDistinguishesOrdinaryAndCompleteArchives()=temporary { dir ->
        val plain=File(dir,"plain.zip")
        archive(plain,"settings.json" to "{}".toByteArray())
        ZipFile(plain).use{ArchiveImport.validateForRestore(it,false,true,false)}
        archive(plain,"settings.json" to "{}".toByteArray(),"local-v1/format" to byteArrayOf(1),"rikka_hub.db" to byteArrayOf(1))
        ZipFile(plain).use {
            assertTrue(runCatching{ArchiveImport.validateForRestore(it,false,true,false)}.isFailure)
            ArchiveImport.validateForRestore(it,true,true,true)
        }
        val outer=File(dir,"outer.zip")
        plain.inputStream().use{FullBackup.write(it,outer.outputStream(),password)}
        ZipFile(outer).use{assertTrue(runCatching{ArchiveImport.validateForRestore(it,false,true,false)}.isFailure)}
        archive(plain,"settings.json" to "{}".toByteArray(),SshSnapshot.ENTRY to ByteArray(44))
        ZipFile(plain).use{assertTrue(runCatching{ArchiveImport.validateForRestore(it,false,true,true)}.isFailure)}
        archive(plain,"settings.json" to "{}".toByteArray(),"rikka_hub.db" to byteArrayOf(1),SshSnapshot.ENTRY to ByteArray(20))
        ZipFile(plain).use{assertTrue(runCatching{ArchiveImport.validateForRestore(it,false,true,true)}.isFailure)}
    }
}
