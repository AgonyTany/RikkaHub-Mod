package me.rerere.mod

import androidx.compose.material3.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.*
import org.junit.Assert.*
import kotlinx.coroutines.*
import me.rerere.mod.runtime.*

class PermissionUiTest {
    @get:org.junit.Rule val ui=createComposeRule()
    @Test fun askAgainAfterGrant() {
        ui.setContent { MaterialTheme(colorScheme=lightColorScheme()) { PluginApprovalHost() } }
        ui.waitForIdle()
        val id=Identity("test","a".repeat(64))
        for (allowed in listOf(true,false)) {
            val scope=CoroutineScope(Dispatchers.Default)
            val result=scope.async { PluginApprovals.ask(id,Access.NETWORK) }
            ui.waitUntil(5000) { PluginApprovals.open.value!=null }
            ui.onNodeWithTag(if(allowed) "grantOnce" else "rejectOnce").performClick()
            assertEquals(allowed,runBlocking { withTimeout(3000) { result.await() } })
            scope.cancel();ui.waitForIdle()
        }
    }
}
