package me.rerere.rikkahub.utils

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.Settings
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
fun main()=runBlocking {
    Dispatchers.setMain(Dispatchers.Default)
    val scope = AppScope()
    val calls = AtomicInteger(0)
    val c = OkHttpClient.Builder().dns(Dns { error("External DNS prohibited") })
        .addInterceptor { calls.incrementAndGet(); error("Play build attempted an update request") }.build()
    try {
        val checker = UpdateChecker(c,scope)
        val settings = MutableStateFlow(Settings())
        val seen = mutableListOf<UiState<UpdateInfo>>()
        val job = launch { checker.visibleUpdateState(settings).collect { seen.add(it) } }
        withTimeout(2_000) { while(seen.isEmpty()) delay(5) }
        settings.value=Settings(init=true)
        settings.value=Settings()
        delay(100)
        check(calls.get()==0 && seen.all {it===UiState.Loading})
        job.cancelAndJoin()
        println("PLAY_UPDATE_GATE calls=0 visibleLoading=true")
    } finally {
        scope.cancel(); scope.coroutineContext[Job]!!.join()
        c.dispatcher.cancelAll();c.dispatcher.executorService.shutdownNow();c.connectionPool.evictAll()
        Dispatchers.resetMain()
    }
}
