package me.rerere.mod

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Read an exported SQLite snapshot and modify only a private staged copy, never the live DB. */
object SshSnapshot {
    const val ENTRY="portable/ssh-v1.bin"
    private fun binding(file:File):ByteArray {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val block=ByteArray(65536)
            while(true) {val n=stream.read(block);if(n<0) break;md.update(block,0,n)}
        }
        return md.digest()
    }
    fun export(snapshot:File,zip:ZipOutputStream,password:CharArray,unsealLocal:(String)->String) {
        val rows=linkedMapOf<String,String>()
        SQLiteDatabase.openDatabase(snapshot.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT id, ssh_config FROM workspaces WHERE ssh_config IS NOT NULL AND type='SSH'",null).use { cursor ->
                while(cursor.moveToNext()) rows[cursor.getString(0)]=cursor.getString(1)
            }
        }
        if(rows.isEmpty()) return
        val encrypted=SshTransfer.seal(rows,password,binding(snapshot),unsealLocal)
        zip.putNextEntry(ZipEntry(ENTRY));zip.write(encrypted);zip.closeEntry()
    }
    fun unlock(snapshot:File,archive:File,password:CharArray,sealLocal:(String)->String):Map<String,String> {
        val bytes=ZipFile(archive).use { zip ->
            val entry=zip.entries().asSequence().filter { it.name==ENTRY }.single()
            zip.getInputStream(entry).use { it.bounded(4*1024*1024+44) }
        }
        return SshTransfer.reopen(bytes,password,binding(snapshot),sealLocal)
    }
    fun install(staging:File,rows:Map<String,String>) {
        if(rows.isEmpty()) return
        SQLiteDatabase.openDatabase(staging.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            try {
                db.compileStatement("UPDATE workspaces SET ssh_config=? WHERE id=? AND type='SSH'").use { statement ->
                    rows.forEach { (id,config)->
                        statement.bindString(1,config);statement.bindString(2,id)
                        check(statement.executeUpdateDelete()==1)
                    }
                }
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null).use { check(it.moveToFirst() && it.getInt(0)==0) }
        }
    }
}
