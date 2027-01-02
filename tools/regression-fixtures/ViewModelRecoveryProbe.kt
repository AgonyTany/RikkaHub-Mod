package me.rerere.rikkahub.utils

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.rerere.mod.UpdateChannel
import me.rerere.mod.UpdateSources
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.Settings
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.*
import org.junit.*
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class EntrySettingsStore(val settingsFlow: StateFlow<Settings>)

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelRecoveryProbe {
    @Before fun mainDispatcher() { Dispatchers.setMain(Dispatchers.Default) }
    @After fun resetDispatcher() { Dispatchers.resetMain() }

    private enum class Mode { OFFLINE, ONLINE, BLOCK_BODY }
    private class Rig : Closeable {
        val scope = AppScope()
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = EntrySettingsStore(MutableStateFlow(Settings()))
        val mode = AtomicReference(Mode.OFFLINE)
        val calls = CopyOnWriteArrayList<String>()
        val reading = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val closed = CountDownLatch(1)
        private val version = "3.5.1.7"
        private val file = "RikkaHub-Mod-$version-arm64-v8a.apk"
        private val url = "https://github.com/AgonyTany/RikkaHub-Mod/releases/download/v$version/$file"
        private val api = """{"tag_name":"v$version","draft":false,"prerelease":false,"body":"fixture","published_at":"2026-12-31T00:00:00Z","assets":[{"name":"$file","state":"uploaded","size":1048576,"browser_download_url":"$url"}]}"""
        private val feed = """{"version":"$version","publishedAt":"2026-12-31T00:00:00Z","changelog":"fixture","downloads":[{"name":"$file","url":"$url","size":"1.0 MB"}]}"""
        private val blockBody = object: ResponseBody() {
            private val src = object: Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    reading.countDown()
                    check(cancelled.await(6, TimeUnit.SECONDS))
                    throw IOException("fixture cancelled")
                }
                override fun close() { closed.countDown() }
                override fun timeout() = Timeout.NONE
            }.buffer()
            override fun contentType(): MediaType?=null
            override fun contentLength()=-1L
            override fun source()=src
        }
        val client = OkHttpClient.Builder().dns(Dns { error("External DNS forbidden") })
            .eventListener(object: EventListener() { override fun canceled(call: Call) { cancelled.countDown() } })
            .addInterceptor { chain ->
                val path=chain.request().url.toString()
                calls.add(path)
                val state=mode.get()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(if(state==Mode.OFFLINE) 503 else 200).message("fixture")
                    .body(when(state) {
                        Mode.OFFLINE -> "offline".toResponseBody()
                        Mode.BLOCK_BODY -> blockBody
                        Mode.ONLINE -> (if(path==UpdateSources.api) api else feed).toResponseBody()
                    }).build()
            }.build()
        val checker=UpdateChecker(client,scope)
        val routes=listOf(UpdateSources.api,UpdateChannel.feed,UpdateSources.rawFeed,UpdateSources.mirror,
            "https://ghproxy.net/https://raw.githubusercontent.com/AgonyTany/RikkaHub-Mod/updates/original.json")
        override fun close() {
            vmScope.cancel(); scope.cancel(); cancelled.countDown(); client.dispatcher.cancelAll()
            runBlocking { withTimeout(3_000) { vmScope.coroutineContext[Job]!!.join();scope.coroutineContext[Job]!!.join() } }
            client.dispatcher.executorService.shutdownNow(); client.connectionPool.evictAll()
        }
    }

    private class Entry(scope: CoroutineScope, flow: Flow<UiState<UpdateInfo>>) {
        val state=MutableStateFlow<UiState<UpdateInfo>>(UiState.Loading)
        private val job=scope.launch { flow.collect { state.value=it } }
        suspend fun close()=job.cancelAndJoin()
        suspend fun error()=(withTimeout(2_000){state.first{it is UiState.Error}} as UiState.Error).error
        suspend fun idle()=withTimeout(2_000){state.first{it===UiState.Idle}}
        suspend fun success()=(withTimeoutOrNull(1_000){state.first{it is UiState.Success}} as? UiState.Success)?.data
    }

    private suspend fun assertFastRecovery(name: String, rig: Rig, state: Flow<UiState<UpdateInfo>>) {
        val first=Entry(rig.scope,state)
        val error=first.error()
        Assert.assertEquals(rig.routes,rig.calls.toList())
        rig.checker.dismissFailure(error); first.idle(); first.close()
        // Same VM object and its same field. A new view subscribes within the old 5s grace period.
        delay(100); rig.mode.set(Mode.ONLINE)
        val reopened=Entry(rig.scope,state)
        val result=reopened.success()
        println("REAL_VM_CHAIN type=$name reopenMs=100 calls=${rig.calls.size} state=${reopened.state.value::class.simpleName}")
        Assert.assertNotNull("$name same-field fast reentry did not recover",result)
        Assert.assertEquals("3.5.1.7",result!!.version)
        reopened.close()
        val again=Entry(rig.scope,state)
        Assert.assertEquals("3.5.1.7",again.success()?.version)
        Assert.assertEquals(rig.routes+UpdateSources.api,rig.calls.toList())
        again.close()
    }

    @Test fun actualChatVmUpdateStateRecoversOnFastReopen()=runBlocking {
        Rig().use {rig ->
            val same=ChatVMUpdateStateSlice(rig.checker,rig.store,rig.vmScope)
            assertFastRecovery("Chat",rig,same.updateState)
        }
    }
    @Test fun actualProfileVmUpdateStateRecoversOnFastReopen()=runBlocking {
        Rig().use {rig ->
            val same=ProfileVMUpdateStateSlice(rig.checker,rig.store,rig.vmScope)
            assertFastRecovery("Profile",rig,same.updateState)
        }
    }
    @Test fun actualChatVmLastEntryCancelsBodyWithoutFiveSecondRetention()=runBlocking {
        Rig().use {rig ->
            rig.mode.set(Mode.BLOCK_BODY)
            val same=ChatVMUpdateStateSlice(rig.checker,rig.store,rig.vmScope)
            val entry=Entry(rig.scope,same.updateState)
            Assert.assertTrue(withContext(Dispatchers.IO){rig.reading.await(2,TimeUnit.SECONDS)})
            entry.close()
            val cancelled = withContext(Dispatchers.IO){rig.cancelled.await(1,TimeUnit.SECONDS)}
            println("REAL_VM_CANCEL type=Chat cancelledWithin1000Ms=$cancelled calls=${rig.calls.size}")
            Assert.assertTrue("Last actual ChatVM entry retained in-progress body",cancelled)
            Assert.assertTrue(withContext(Dispatchers.IO){rig.closed.await(1,TimeUnit.SECONDS)})
            Assert.assertEquals(listOf(UpdateSources.api),rig.calls.toList())
            rig.mode.set(Mode.ONLINE)
            val entered=Entry(rig.scope,same.updateState)
            Assert.assertEquals("3.5.1.7",entered.success()?.version)
            Assert.assertEquals(listOf(UpdateSources.api,UpdateSources.api),rig.calls.toList())
            entered.close()
        }
    }
}
