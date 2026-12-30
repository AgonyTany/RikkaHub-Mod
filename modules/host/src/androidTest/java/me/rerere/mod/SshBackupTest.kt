package me.rerere.mod

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.junit.Test
import org.junit.Assert.*

class SshBackupTest {
    @Test fun restoreToDifferentDeviceKey() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"ssh-fixture").toFile()
        val vault=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        val label="fixture-"+java.util.UUID.randomUUID().toString()
        fun create(alias:String)=KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build())
        }.generateKey()
        val old=create(label);val fresh=create(label+"-new")
        fun lock(k:javax.crypto.SecretKey,s:String):String {
            val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,k)
            return Base64.getEncoder().encodeToString(c.iv+c.doFinal(s.toByteArray()))
        }
        fun unlock(k:javax.crypto.SecretKey,s:String):String {
            val bytes=Base64.getDecoder().decode(s);val c=Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE,k,GCMParameterSpec(128,bytes,0,12))
            return c.doFinal(bytes,12,bytes.size-12).decodeToString()
        }
        val password="test-password-only".toCharArray()
        try {
            val snap=File(dir,"db");val zip=File(dir,"fixture.zip")
            val fake="""{"host":"example.invalid","encryptedPassword":"${lock(old,"fake-pass")}","jumpHost":{"encryptedPrivateKey":"${lock(old,"fake-key")}"}}"""
            SQLiteDatabase.openOrCreateDatabase(snap,null).use { db ->
                db.execSQL("CREATE TABLE workspaces(id TEXT PRIMARY KEY,type TEXT,ssh_config TEXT)")
                db.execSQL("INSERT INTO workspaces VALUES('one','SSH',?)",arrayOf<Any>(fake))
            }
            ZipOutputStream(zip.outputStream()).use { SshSnapshot.export(snap,it,password){ v->unlock(old,v) } }
            val staged=snap.copyTo(File(dir,"staging"));val before=staged.readBytes()
            assertTrue(runCatching { SshSnapshot.unlock(staged,zip,"wrong-password".toCharArray()){lock(fresh,it)} }.isFailure)
            assertArrayEquals(before,staged.readBytes())
            val entries=SshSnapshot.unlock(staged,zip,password){lock(fresh,it)}
            SshSnapshot.install(staged,entries)
            SQLiteDatabase.openDatabase(staged.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT ssh_config FROM workspaces",null).use { cursor ->
                    assertTrue(cursor.moveToFirst());val obj=org.json.JSONObject(cursor.getString(0))
                    assertEquals("fake-pass",unlock(fresh,obj.getString("encryptedPassword")))
                    assertEquals("fake-key",unlock(fresh,obj.getJSONObject("jumpHost").getString("encryptedPrivateKey")))
                }
            }
            assertArrayEquals(before,snap.readBytes())
        } finally { password.fill('0');vault.deleteEntry(label);vault.deleteEntry(label+"-new");dir.deleteRecursively() }
    }
}
