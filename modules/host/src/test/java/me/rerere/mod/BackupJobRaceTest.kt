package me.rerere.mod

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BackupJobRaceTest {
    @Test fun cancelBetweenClaimAndTaskAttachmentDoesNotStartWork() = runBlocking<Unit> {
        val spec=BackupJobs.JobSpec(null) {_,_->}
        spec.claimed=true
        var ran=false
        spec.cancelClaimed()
        val task=launch(start=CoroutineStart.LAZY) {ran=true}
        spec.attachTask(task)
        task.start()
        task.join()
        assertTrue(task.isCancelled)
        assertFalse(ran)
    }
}
