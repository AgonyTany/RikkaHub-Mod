package me.rerere.mod.runtime

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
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

    @Test(timeout=20000) fun cancelledWorkerDrainsBeforeNextInvocation()=runBlocking {
        val engine=IsolatedEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        assertNotEquals(Process.myUid(),engine.workerUid())
        val task=async {
            engine.run("x=>{const deadline=Date.now()+3500;while(Date.now()<deadline){};return x}","1",5000)
        }
        try {
            // Wait for the actual service to report an accepted execution in progress;
            // elapsed delay alone could cancel before the worker was ever started.
            withTimeout(5000L) {
                while(engine.workerStatus()!=failure(Fault.BUSY)) {
                    assertFalse("Worker completed before entering the cancellation path",task.isCompleted)
                    delay(10)
                }
            }
            assertFalse(task.isCompleted)
            task.cancelAndJoin()
        } finally {task.cancelAndJoin()}
        assertEquals(Outcome.Success("2"),engine.run("x=>x","2",3000))
    }
}
