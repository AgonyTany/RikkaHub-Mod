package me.rerere.mod
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
class NormalCatalogCacheOrderTest {
    @Test fun olderSameSourceRefreshMustNotReplaceLaterRefreshOfflineCache() {
        val dir=Files.createTempDirectory("normal-catalog-order").toFile()
        val source=Marketplace.DEFAULT
        val index=checkNotNull(javaClass.getResourceAsStream("/market/index.json")).use{it.readBytes()}
        val oldAuthor=Marketplace.parse(source,index).single().author
        fun snapshot(label:String)=index.decodeToString().replace("\"$oldAuthor\"","\"$label\"").toByteArray()
        val oldEntered=CountDownLatch(1);val oldRelease=CountDownLatch(1)
        val worker=Executors.newSingleThreadExecutor()
        try {
            val oldLoad=worker.submit<CatalogResult>{
                Marketplace(dir){
                    oldEntered.countDown()
                    check(oldRelease.await(5,TimeUnit.SECONDS))
                    snapshot("Earlier normal response")
                }.load(source)
            }
            assertTrue(oldEntered.await(3,TimeUnit.SECONDS))
            val latest=Marketplace(dir){snapshot("Later normal response")}.load(source)
            assertEquals("Later normal response",latest.listings.single().author)
            oldRelease.countDown()
            assertEquals("Earlier normal response",oldLoad.get(3,TimeUnit.SECONDS).listings.single().author)
            val offline=Marketplace(dir){throw IOException("synthetic offline")}.load(source)
            assertTrue(offline.cached)
            println("NORMAL_CACHE afterLaterSuccess=${latest.listings.single().author} afterOldCompletion=${offline.listings.single().author}")
            assertEquals("Later normal response",offline.listings.single().author)
        } finally {oldRelease.countDown();worker.shutdownNow();dir.deleteRecursively()}
    }

    private val a="one/catalog"
    private val b="two/catalog"
    private val index=checkNotNull(javaClass.getResourceAsStream("/market/index.json")).use{it.readBytes()}
    private val originalAuthor=Marketplace.parse(a,index).single().author
    private fun snapshot(label:String)=index.decodeToString().replace("\"$originalAuthor\"","\"$label\"").toByteArray()
    private fun online(dir:java.io.File,repo:String,label:String)=Marketplace(dir){snapshot(label)}.load(repo)
    private fun offline(dir:java.io.File,repo:String)=Marketplace(dir){throw IOException("synthetic offline")}.load(repo).also{assertTrue(it.cached)}
    private fun author(result:CatalogResult)=result.listings.single().author

    private fun slow(dir:java.io.File,repo:String,body:(release:()->Unit,result:()->CatalogResult)->Unit) {
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val worker=Executors.newSingleThreadExecutor()
        try {
            val result=worker.submit<CatalogResult>{
                Marketplace(dir){
                    entered.countDown()
                    check(release.await(5,TimeUnit.SECONDS))
                    snapshot("Pending earlier response")
                }.load(repo)
            }
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            body({release.countDown()},{result.get(3,TimeUnit.SECONDS)})
        } finally {
            release.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS))
        }
    }

    @Test fun failedNewerRefreshDoesNotSuppressPendingSuccessfulRefresh() {
        val dir=Files.createTempDirectory("market-failed-newer").toFile()
        try {
            online(dir,a,"Seed response")
            slow(dir,a){release,result->
                assertEquals("Seed response",author(offline(dir,a)))
                release()
                assertFalse(result().cached)
                assertEquals("Pending earlier response",author(offline(dir,a)))
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun cancelledNewerRefreshDoesNotSuppressPendingSuccessfulRefresh() {
        val dir=Files.createTempDirectory("market-cancelled-newer").toFile()
        try {
            online(dir,a,"Seed response")
            slow(dir,a){release,result->
                assertThrows(kotlinx.coroutines.CancellationException::class.java){
                    Marketplace(dir){throw kotlinx.coroutines.CancellationException("synthetic cancel")}.load(a)
                }
                assertEquals("Seed response",author(offline(dir,a)))
                release()
                assertFalse(result().cached)
                assertEquals("Pending earlier response",author(offline(dir,a)))
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun newerFailureAndCancellationDoNotForgetCommittedLaterResponse() {
        val dir=Files.createTempDirectory("market-cache-generation").toFile()
        try {
            slow(dir,a){release,result->
                assertEquals("Committed later response",author(online(dir,a,"Committed later response")))
                assertEquals("Committed later response",author(offline(dir,a)))
                assertThrows(kotlinx.coroutines.CancellationException::class.java){
                    Marketplace(dir){throw kotlinx.coroutines.CancellationException("synthetic cancel")}.load(a)
                }
                release();assertEquals("Pending earlier response",author(result()))
                assertEquals("Committed later response",author(offline(dir,a)))
            }
            // Once all overlapping loads finish, future normal successes still replace the cache.
            online(dir,a,"Following sequential response")
            assertEquals("Following sequential response",author(offline(dir,a)))
        } finally {dir.deleteRecursively()}
    }

    @Test fun newerFailedCacheWriteDoesNotSuppressOlderSuccessfulWrite() {
        val dir=Files.createTempDirectory("market-cache-write-failure").toFile()
        try {
            slow(dir,a){release,result->
                val target=java.io.File(dir,"${a.toByteArray().digest()}.json")
                assertTrue(target.mkdir())
                val sentinel=java.io.File(target,"preserve.txt").apply{writeText("unchanged")}
                assertThrows(IOException::class.java){online(dir,a,"Cannot persist")}
                assertEquals("unchanged",sentinel.readText())
                assertTrue(target.deleteRecursively())
                release();assertFalse(result().cached)
                assertEquals("Pending earlier response",author(offline(dir,a)))
                assertFalse(dir.listFiles()!!.any{it.name.endsWith(".tmp")})
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun otherRepositoryAndOtherHomeDoNotSuppressPendingCommit() {
        val dir=Files.createTempDirectory("market-cache-repo").toFile()
        val other=Files.createTempDirectory("market-cache-other-home").toFile()
        try {
            slow(dir,a){release,result->
                online(dir,b,"Different repository")
                online(other,a,"Different market home")
                release();assertFalse(result().cached)
                assertEquals("Pending earlier response",author(offline(dir,a)))
                assertEquals("Different repository",author(offline(dir,b)))
                assertEquals("Different market home",author(offline(other,a)))
            }
        } finally {dir.deleteRecursively();other.deleteRecursively()}
    }

    @Test fun equivalentHomePathsShareTheSameCacheOrdering() {
        val dir=Files.createTempDirectory("market-cache-alias").toFile()
        try {
            slow(dir,a){release,result->
                online(java.io.File(dir,"."),a,"Latest equivalent home")
                release();assertFalse(result().cached)
                assertEquals("Latest equivalent home",author(offline(dir,a)))
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun ordinarySequentialCacheAndMalformedCatalogFallbackRemainUnchanged() {
        val dir=Files.createTempDirectory("market-cache-sequential").toFile()
        try {
            assertThrows(IOException::class.java){Marketplace(dir){throw IOException("synthetic offline without cache")}.load(a)}
            assertFalse(online(dir,a,"First success").cached)
            assertFalse(online(dir,a,"Next success").cached)
            val cached=Marketplace(dir){"not a catalog".toByteArray()}.load(a)
            assertTrue(cached.cached)
            assertEquals("Next success",author(cached))
            assertEquals("Next success",author(offline(dir,a)))
        } finally {dir.deleteRecursively()}
    }
}
