package me.rerere.mod
import org.junit.Test
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import me.rerere.mod.runtime.Identity

class ResourceSyncTest {
    @Test fun reuseAndRefuseChanges() = runBlocking {
        val dir=mutableMapOf<String,String>();var writes=0
        val sync=ResourceSync({dir.getValue(it)},{k,v -> check(k !in dir);writes++;dir[k]=v})
        val id=Identity("fixture","a".repeat(64))
        suspend fun copy(name:String)=sync.sync(id,mapOf("helper.py" to "x = 1"),listOf(name)){true}
        assertEquals(copy("helper.py"),copy("helper.py"));assertEquals(1,writes)
        val path=dir.keys.single();dir[path]="user file"
        assertTrue(runCatching {copy("helper.py")}.isFailure)
        assertTrue(runCatching {copy("../helper.py")}.isFailure)
        assertEquals("user file",dir[path]);assertEquals(1,writes)
    }
    @Test fun revokeBeforeWrite() = runBlocking {
        var ok=true;var writes=0
        val sync=ResourceSync({ok=false;throw java.io.FileNotFoundException()},{_,_->writes++})
        val out=runCatching {sync.sync(Identity("sample","b".repeat(64)),mapOf("a" to "text"),listOf("a")){ok}}
        assertTrue(out.isFailure);assertEquals(0,writes)
    }
}
