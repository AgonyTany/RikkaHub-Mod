package me.rerere.mod

import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test

class UpdateCardTest {
    @get:Rule val ui=createComposeRule()
    @Test fun dismissUpdateError() {
        var error by mutableStateOf(1)
        var hidden by mutableStateOf(0)
        ui.setContent { MaterialTheme(colorScheme=darkColorScheme()) {
            if (error!=hidden) UpdateFailureCard("检查更新失败","Failed to fetch update info","关闭") { hidden=error }
        } }
        ui.onNodeWithTag("dismiss-update-error").assertIsDisplayed().performClick()
        ui.onNodeWithText("检查更新失败").assertDoesNotExist()
        ui.runOnIdle { error++ };ui.onNodeWithTag("dismiss-update-error").assertIsDisplayed()
    }
    @Test fun retryUpdateErrorLeavesDismissAvailable() {
        var retries=0
        var dismissed by mutableStateOf(false)
        ui.setContent { MaterialTheme(colorScheme=darkColorScheme()) {
            if (!dismissed) UpdateFailureCard(
                title="检查更新失败",
                detail="Failed to fetch update info",
                close="关闭",
                retryLabel="重试",
                retryAction={retries++},
                dismiss={dismissed=true},
            )
        } }
        ui.onNodeWithTag("retry-update-error").assertIsDisplayed().performClick()
        ui.runOnIdle { org.junit.Assert.assertEquals(1,retries) }
        ui.onNodeWithTag("dismiss-update-error").assertIsDisplayed().performClick()
        ui.onNodeWithTag("retry-update-error").assertDoesNotExist()
    }
}
