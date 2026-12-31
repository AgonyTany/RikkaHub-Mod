package me.rerere.mod

import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files

class MarketTest {
    private val data=checkNotNull(javaClass.getResourceAsStream("/market/index.json")).use {it.readBytes()}
    @Test fun rejectSubstitutionOrInvalidSources() {
        val item=Marketplace.parse(Marketplace.DEFAULT,data).single()
        assertTrue(item.compatible)
        assertThrows(IllegalArgumentException::class.java){item.verified(byteArrayOf(0))}
        for(bad in listOf("owner/repo/releases/latest","http://evil.invalid","foo/../repo","foo/repo?ref=bad")) {
            assertThrows(IllegalArgumentException::class.java){Marketplace.source(bad)}
        }
    }
    @Test fun cacheIsSeparatePerOrigin() {
        val dir=Files.createTempDirectory("market").toFile()
        try {
            val market=Marketplace(dir){data}
            market.saveSources(listOf("one/catalog","ONE/catalog"));assertEquals(2,market.sources().size)
            assertFalse(market.load("one/catalog").cached)
            val offline=Marketplace(dir){error("offline")}
            assertTrue(offline.load("one/catalog").cached)
            assertTrue(runCatching {offline.load("two/catalog")}.isFailure)
            assertTrue(Marketplace(dir){"bad".toByteArray()}.load("one/catalog").cached)
            assertEquals(Marketplace.DEFAULT,market.saveSources(emptyList()).single())
        } finally {dir.deleteRecursively()}
    }
}
