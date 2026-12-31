package me.rerere.rikkahub
import kotlinx.coroutines.*
private const val TAG = "RikkaHubApp"
class AppScope : CoroutineScope by CoroutineScope(
    SupervisorJob() +
        Dispatchers.Main +
        CoroutineName("AppScope") +
        CoroutineExceptionHandler { _, e -> android.util.Log.e(TAG, "AppScope exception", e) }
)
object BuildConfig {
    const val VERSION_NAME = "3.5.1.6"
    const val IS_PLAY_STORE = false
}
