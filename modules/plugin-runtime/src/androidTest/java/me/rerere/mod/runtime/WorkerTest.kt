package me.rerere.mod.runtime

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkerTest {
    @Test fun isolatedAndRecoverable() = runBlocking {
        val engine = IsolatedEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        assertNotEquals(Process.myUid(),engine.workerUid())
        assertEquals(Outcome.Success("42"),engine.run("x=>x+1","41",3000))
        assertEquals(failure(Fault.TIMEOUT),engine.run("x=>{while(true){}}","{}",300))
        assertEquals(Outcome.Success("7"),engine.run("x=>x","7",3000))
    }
}
