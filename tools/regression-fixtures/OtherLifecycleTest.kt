package me.rerere.mediagen.provider.providers

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import me.rerere.oauth.OAuthHttpClient

@RunWith(Parameterized::class)
class OtherLifecycleTest(private val c: Case) {
    class Case(val label:String, val body:String, val checkResult:(Any?)->Boolean, val invoke:suspend (OkHttpClient)->Any?, val nullError:Boolean=false) {
        override fun toString()=label
    }
    companion object {
        private const val endpoint="https://fixture.invalid"
        private fun call(c:OkHttpClient)=c.newCall(Request.Builder().url(endpoint).build())
        @JvmStatic @Parameterized.Parameters(name="{0}") fun all():List<Array<Case>> = listOf(
            Case("asr/deepseek","""{"text":"fixture"}""",{it=="fixture"},{ConsumerSlices.deepseek(call(it))}),
            Case("asr/mimo","""{"choices":[{"message":{"content":"fixture"}}]}""",{it=="fixture"},{ConsumerSlices.mimo(call(it))}),
            Case("asr/step","event: transcript.text.done\ndata: {\"text\":\"fixture\"}\n\n",{it=="fixture"},{ConsumerSlices.step(call(it))}),
            Case("claude/models","""{"data":[]}""",{it=="""{"data":[]}"""},{ConsumerSlices.claude(call(it))}),
            Case("account/jwks","""{"keys":[]}""",{(it as kotlinx.serialization.json.JsonObject).containsKey("keys")},{ConsumerSlices.jwks(call(it))}),
            Case("account/userinfo","""{"email":"fixture@example.invalid"}""",{it=="fixture@example.invalid"},{ConsumerSlices.userinfo(call(it))},true),
        ).map{arrayOf(it)}
    }
    class F(body:String,code:Int,blocked:Boolean) {
        val entered=CountDownLatch(1);val release=CountDownLatch(if(blocked)1 else 0);val closed=AtomicBoolean();val count=AtomicInteger();val call=AtomicReference<Call>()
        private val payload=Buffer().writeUtf8(body)
        private val source=object:Source{
            override fun timeout()=Timeout.NONE
            override fun close(){closed.set(true);release.countDown()}
            override fun read(sink:Buffer,byteCount:Long):Long {
                entered.countDown()
                while(!release.await(10,TimeUnit.MILLISECONDS)){if(call.get().isCanceled()) throw IOException("cancelled fixture")}
                if(call.get().isCanceled()) throw IOException("cancelled fixture")
                return payload.read(sink,byteCount)
            }
        }.buffer()
        val client=OkHttpClient.Builder().dns { error("UNEXPECTED DNS") }.addInterceptor { chain ->
            count.incrementAndGet();call.set(chain.call())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
             .body(object:ResponseBody(){override fun contentType():MediaType?=null;override fun contentLength()=-1L;override fun source():BufferedSource=source}).build()
        }.build()
        fun dispose(){release.countDown();client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()}
    }
    @Test fun exactSuccessCloses()=runBlocking{
        val f=F(c.body,200,false)
        try{assertTrue("wrong detached result",c.checkResult(c.invoke(f.client)));assertEquals(1,f.count.get());assertTrue(f.closed.get())}finally{f.dispose()}
    }
    @Test fun statusFailureClosesAndDoesNotRetry()=runBlocking{
        val f=F("""{"message":"fixture"}""",503,false)
        try{
            val result=runCatching{c.invoke(f.client)}
            if(c.nullError){
                assertNull(result.getOrThrow())
            }else{assertTrue("wrong failure "+result.exceptionOrNull(),result.exceptionOrNull()?.message.orEmpty().contains("503"))}
            assertEquals(1,f.count.get());assertTrue("response not closed on HTTP error",f.closed.get())
        }finally{f.dispose()}
    }
    @Test fun callerCancellationReachesOriginalCall()=runBlocking{
        val f=F(c.body,200,true)
        val job=launch(Dispatchers.IO){c.invoke(f.client)}
        try{
            assertTrue("response body read didn't start",withContext(Dispatchers.IO){f.entered.await(5,TimeUnit.SECONDS)})
            job.cancel();repeat(100){if(!f.call.get().isCanceled())delay(10)}
            assertTrue("caller cancelled but HTTP Call still active",f.call.get().isCanceled())
        }finally{f.release.countDown();job.join();f.dispose()}
        repeat(100){if(!f.closed.get())delay(10)}
        assertTrue(f.closed.get());assertEquals(1,f.count.get())
    }
}


class AtomicRefreshLifecycleTest {
    @Test fun committedMcpRotationPersistsOnceAfterCallerCancellation()=runBlocking {
        val f=OtherLifecycleTest.F("""{"access_token":"fixture-new","expires_in":3600,"refresh_token":"fixture-rotated"}""",200,true)
        val c=me.rerere.rikkahub.data.ai.mcp.RefreshSlice(OAuthHttpClient(f.client))
        val old=c.latest
        val job=launch(Dispatchers.IO){c.ensureFreshToken(old)}
        try {
            assertTrue(withContext(Dispatchers.IO){f.entered.await(5,TimeUnit.SECONDS)})
            job.cancel()
            // Releasing the already dispatched rotation is allowed; credentials must be saved with the lock held.
            f.release.countDown()
            job.join()
            c.awaitWorkers()
            assertEquals("fixture-rotated",c.latest.commonOptions.oauth?.refreshToken)
            assertEquals(1,f.count.get())
            assertEquals("fixture-new",c.ensureFreshToken(old).commonOptions.oauth?.accessToken)
            assertEquals(1,f.count.get())
        }finally{f.release.countDown();job.cancelAndJoin();f.dispose()}
    }
}

class AtomicRefreshBoundaryTest {
    @Test fun requesterStopDoesNotWaitForAlreadyDispatchedRefresh()=runBlocking{
        val f=OtherLifecycleTest.F("""{"access_token":"fixture-new","expires_in":3600,"refresh_token":"fixture-rotated"}""",200,true)
        val c=me.rerere.rikkahub.data.ai.mcp.RefreshSlice(OAuthHttpClient(f.client))
        val job=launch(Dispatchers.IO){c.ensureFreshToken(c.latest)}
        try{
            assertTrue(withContext(Dispatchers.IO){f.entered.await(5,TimeUnit.SECONDS)})
            job.cancel()
            assertEquals("caller stop waits on blocked refresh",true,withTimeoutOrNull(300){job.join();true})
            assertFalse("dispatched rotating request must finish",f.call.get().isCanceled())
        }finally{f.release.countDown();job.join();c.awaitWorkers();f.dispose()}
        assertEquals("fixture-rotated",c.latest.commonOptions.oauth?.refreshToken);assertEquals(1,f.count.get())
    }
    @Test fun explicitRevocationWhileRefreshIsInFlightIsNotOverwritten()=runBlocking{
        val f=OtherLifecycleTest.F("""{"access_token":"fixture-new","expires_in":3600,"refresh_token":"fixture-rotated"}""",200,true)
        val c=me.rerere.rikkahub.data.ai.mcp.RefreshSlice(OAuthHttpClient(f.client))
        val job=launch(Dispatchers.IO){c.ensureFreshToken(c.latest)}
        try{
            assertTrue(withContext(Dispatchers.IO){f.entered.await(5,TimeUnit.SECONDS)})
            c.revoke();job.cancel();f.release.countDown();job.join();c.awaitWorkers()
            assertNull("previous rotation must not restore revoked authorization",c.latest.commonOptions.oauth)
            assertEquals(1,f.count.get())
        }finally{f.release.countDown();job.cancelAndJoin();c.awaitWorkers();f.dispose()}
    }
    @Test fun cancelledWaitingCallerDoesNotDispatchAfterPriorFailedRefresh()=runBlocking{
        val f=OtherLifecycleTest.F("""{"message":"fixture error"}""",503,true)
        val c=me.rerere.rikkahub.data.ai.mcp.RefreshSlice(OAuthHttpClient(f.client))
        val first=launch(Dispatchers.IO){c.ensureFreshToken(c.latest)}
        try{
            assertTrue(withContext(Dispatchers.IO){f.entered.await(5,TimeUnit.SECONDS)})
            val queued=launch(Dispatchers.IO){c.ensureFreshToken(c.latest)}
            delay(100);queued.cancelAndJoin();f.release.countDown();first.join();c.awaitWorkers()
            assertEquals("no new refresh for cancelled waiter",1,f.count.get())
        }finally{f.release.countDown();first.cancelAndJoin();c.awaitWorkers();f.dispose()}
    }
}
