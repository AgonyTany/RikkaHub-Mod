package me.rerere.mod

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Ordinary edits use the actual persistent store and current snapshot publication contract. */
class MarketSourceEditTest {
    private val a="one/catalog";private val b="two/catalog";private val c="three/catalog"
    private val default=Marketplace.DEFAULT
    private fun add(value:String)=MarketSourceEdit.Add(value)
    private fun remove(value:String)=MarketSourceEdit.Remove(value)
    private data class Case(val name:String,val initial:List<String>,val first:MarketSourceEdit,val second:MarketSourceEdit,val expected:List<String>)
    private val cases=listOf(
        Case("add-add AB",emptyList(),add(a),add(b),listOf(a,b)),
        Case("add-add BA",emptyList(),add(b),add(a),listOf(b,a)),
        Case("del-del AB",listOf(a,b,c),remove(a),remove(b),listOf(c)),
        Case("del-del BA",listOf(a,b,c),remove(b),remove(a),listOf(c)),
        Case("add-del",listOf(a,b),add(c),remove(a),listOf(b,c)),
        Case("del-add",listOf(a,b),remove(a),add(c),listOf(b,c)),
    )

    @Test fun sixOrderedInteractionsUseLatestStoreNotOriginalVisibleSnapshot() {
        for(case in cases) {
            val dir=Files.createTempDirectory("market-ordered").toFile()
            try {
                val first=Marketplace(dir)
                first.saveSources(case.initial)
                // Both actions are chosen from the original visible list; no replacement list is retained.
                val second=Marketplace(dir)
                val one=first.editSource(case.first)
                val two=second.editSource(case.second)
                assertTrue(two.stamp>one.stamp)
                assertEquals(listOf(default)+case.expected,two.values)
                assertEquals(two.values,first.sources())
                println("MARKET_ACTION ${case.name} current=${two.values}")
            } finally {dir.deleteRecursively()}
        }
    }

    @Test fun distinctCatalogInstancesSerializeGenuinelyConcurrentActions() {
        val executor=Executors.newFixedThreadPool(2)
        try {
            for(case in cases) repeat(5) {
                val dir=Files.createTempDirectory("market-concurrent").toFile()
                try {
                    val first=Marketplace(dir);val second=Marketplace(dir)
                    first.saveSources(case.initial)
                    val ready=CountDownLatch(2);val start=CountDownLatch(1)
                    fun launch(store:Marketplace,action:MarketSourceEdit)=executor.submit<MarketSourcesSnapshot> {
                        ready.countDown();check(start.await(3,TimeUnit.SECONDS))
                        store.editSource(action)
                    }
                    val f=launch(first,case.first);val s=launch(second,case.second)
                    assertTrue(ready.await(3,TimeUnit.SECONDS));start.countDown()
                    val left=f.get(3,TimeUnit.SECONDS);val right=s.get(3,TimeUnit.SECONDS)
                    val actual=first.sources()
                    assertEquals((listOf(default)+case.expected).toSet(),actual.toSet())
                    assertEquals(actual,left.accept(right).values)
                    assertEquals(actual,right.accept(left).values)
                } finally {dir.deleteRecursively()}
            }
            println("MARKET_ACTION concurrent=30 allCommutativeResultsPreserved=true")
        } finally {executor.shutdownNow()}
    }

    @Test fun canonicalDuplicateDefaultAndEmptySourceRules() {
        val dir=Files.createTempDirectory("market-canonical").toFile()
        val executor=Executors.newFixedThreadPool(2)
        try {
            val first=Marketplace(dir);val second=Marketplace(dir)
            val start=CountDownLatch(1)
            val f=executor.submit<Boolean>{start.await();runCatching{first.editSource(add(a))}.isSuccess}
            val s=executor.submit<Boolean>{start.await();runCatching{second.editSource(add(a.uppercase()))}.isSuccess}
            start.countDown()
            assertEquals(1,listOf(f.get(3,TimeUnit.SECONDS),s.get(3,TimeUnit.SECONDS)).count {it})
            assertEquals(2,first.sources().size)
            assertTrue(first.sources().last().equals(a,true))
            assertThrows(IllegalArgumentException::class.java){first.editSource(add(""))}
            assertThrows(IllegalArgumentException::class.java){first.editSource(add(default.lowercase()))}
            assertThrows(IllegalArgumentException::class.java){first.editSource(remove(default.uppercase()))}
            val normalized=first.saveSources(listOf(default.lowercase(),a,a.uppercase()))
            assertEquals(listOf(default,a),normalized)
            assertEquals(a,File(dir,"market-sources.txt").readText())
        } finally {executor.shutdownNow();dir.deleteRecursively()}
    }

    @Test fun deleteThenReaddAndReversedPublicationDoNotRestoreOldSnapshot() {
        val dir=Files.createTempDirectory("market-readd").toFile()
        try {
            val market=Marketplace(dir)
            market.saveSources(listOf(a,b))
            val old=market.sourceSnapshot()
            val deleted=market.editSource(remove(a))
            assertNull(deleted.canonical(a))
            // A delayed source removal selects the built-in fallback; an old
            // operation failure is not a failure of that new source/generation.
            val fallback=deleted.canonical(a) ?: default
            assertEquals(default,fallback)
            assertFalse(marketFailureForGeneration(false,fallback,2,a,1))
            assertTrue(marketFailureForGeneration(false,fallback,2,fallback,2))
            assertTrue(marketFailureForGeneration(true,fallback,2,a,1))
            val readded=market.editSource(add(a.uppercase()))
            assertEquals(a.uppercase(),readded.canonical(a))
            val late=Marketplace(dir).sourceSnapshot()
            assertEquals(late,late.accept(deleted).accept(old).accept(readded))
            assertEquals(late.values,market.sources())
            assertEquals(late.values,market.editSource(remove("absent/catalog")).values)
            println("MARKET_ACTION deleteReadd=true lateCallbackIgnored=true")
        } finally {dir.deleteRecursively()}
    }

    @Test fun sourceLimitAndFailedAtomicWriteDoNotCorruptPreviousState() {
        val dir=Files.createTempDirectory("market-failure").toFile()
        try {
            val market=Marketplace(dir)
            val custom=(0 until 32).map {"owner/catalog$it"}
            market.saveSources(custom)
            val file=File(dir,"market-sources.txt")
            val before=file.readBytes()
            assertThrows(IllegalArgumentException::class.java){market.editSource(add("owner/extra"))}
            assertArrayEquals(before,file.readBytes())
            assertEquals(listOf(default)+custom,market.sources())
            // A normal filesystem problem: a nonempty directory occupies the target path.
            assertTrue(file.delete());assertTrue(file.mkdir())
            val sentinel=File(file,"keep.txt");sentinel.writeText("prior bytes")
            assertTrue(runCatching{market.editSource(add(a))}.isFailure)
            assertEquals("prior bytes",sentinel.readText())
            assertFalse(dir.listFiles().orEmpty().any{it.name.endsWith(".tmp")})
            file.deleteRecursively()
            assertEquals(listOf(default,a),market.editSource(add(a)).values)
        } finally {dir.deleteRecursively()}
    }

    @Test fun canceledCatalogLoadDoesNotBecomeCachedSuccessAndCurrentRepoGenerationIsBound() {
        val dir=Files.createTempDirectory("market-cancel").toFile()
        val index=checkNotNull(javaClass.getResourceAsStream("/market/index.json")).use{it.readBytes()}
        try {
            val market=Marketplace(dir){index}
            market.saveSources(listOf(a,b))
            val old=market.load(a)
            val result=market.load(b)
            val cancel=Marketplace(dir){throw CancellationException("fixture cancelled")}
            assertThrows(CancellationException::class.java){cancel.load(a)}
            assertFalse(market.load(a).cached)
            val stale=MarketCatalogSnapshot(a,1,old)
            val fresh=MarketCatalogSnapshot(b,2,result)
            assertNull(stale.current(b,2))
            assertNull(stale.current(a,2))
            assertEquals(result,fresh.current(b,2))
            assertEquals(b,fresh.current(b,2)!!.listings.single().repo)
            // Batch completion is owned by the same selected source and generation,
            // not just by its result count or a source with the same name later.
            val completed=MarketBatchSummary(a,1,1,1)
            assertEquals("1 / 1",completed.current(a,1))
            assertNull(completed.current(b,2))
            assertNull(completed.current(a,3))
            assertNull(completed.current(a,2))
            assertEquals("0 / 1",MarketBatchSummary(b,2,0,1).current(b,2))
            // Delayed batch/detail failure receipts use exactly the same source
            // and generation boundary, while preserving a current visible failure.
            assertFalse(marketFailureForGeneration(false,b,2,a,1))
            assertTrue(marketFailureForGeneration(false,b,2,b,2))
            assertTrue(marketFailureForGeneration(true,b,2,a,1))
            assertFalse(marketFailureForGeneration(false,a,2,a,1))
            assertFalse(marketFailureForGeneration(false,a,3,a,1))
            assertTrue(marketFailureForGeneration(false,a,3,a,3))
            println("MARKET_ACTION cancellationPropagates=true staleCatalogRejected=true")
        } finally {dir.deleteRecursively()}
    }
}
