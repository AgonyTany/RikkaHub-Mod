package me.rerere.mod

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BackupServiceTest {
    @get:Rule val ui=createComposeRule()
    @Test fun serviceSurvivesCallerAndCancels() {
        ui.setContent { Text("Backup fixture") };ui.waitForIdle()
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            withTimeout(30000) {
                val started=CompletableDeferred<CharArray>()
                val done=CompletableDeferred<Unit>()
                val pass="fixture-only-password".toCharArray()
                val job=BackupJobs.start(app,pass) { key, report ->
                    report("42%");started.complete(checkNotNull(key));done.await()
                }
                val local=started.await()
                assertNotSame(pass,local);assertArrayEquals(pass,local)
                assertTrue(runCatching {BackupJobs.start(app,null){_,_->}}.isFailure)
                val waiter=launch { job.await() };waiter.cancelAndJoin()
                assertFalse(job.isCompleted)
                done.complete(Unit);job.await();assertTrue(local.all { it.code==0 })
                assertNull(BackupJobs.progress.value)
                val next=CompletableDeferred<Unit>()
                val cancel=BackupJobs.start(app,null) { _,_->next.complete(Unit);awaitCancellation() }
                next.await();BackupJobs.cancel();cancel.join()
                assertTrue(cancel.isCancelled);assertNull(BackupJobs.progress.value)
            }
        }
    }
}
