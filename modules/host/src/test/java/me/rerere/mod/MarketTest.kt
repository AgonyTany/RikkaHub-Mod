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

    @Test fun detailInstallAndUpgradeHaveDifferentEligibility() {
        val dir=Files.createTempDirectory("market-detail").toFile()
        try {
            val repo=Marketplace.DEFAULT
            val item=Marketplace.parse(repo,data).single()
            val installed=Installed("a".repeat(64),origin=repo,catalog=true)
            val row=PluginRow(item.spec.copy(version="0.9.0"),installed,me.rerere.mod.runtime.Identity(item.spec.id,"b".repeat(64)))
            val market=Marketplace(dir){data}
            fun allowed(old:PluginRow?, cached:Boolean, listing:Listing=item):Boolean {
                val result=CatalogResult(listOf(listing),cached)
                val updates=market.updateList(LibraryState(listOfNotNull(old)),repo,result)
                return listing.canInstallFromDetails(old,updates)
            }
            assertTrue(allowed(null,true)) // A cached index does not disallow first install.
            assertFalse(allowed(null,false,item.copy(spec=item.spec.copy(api=999))))
            assertTrue(allowed(row,false))
            assertFalse(allowed(row,true))
            assertFalse(allowed(row.copy(version=installed.copy(catalog=false)),false))
            assertFalse(allowed(row.copy(spec=item.spec),false))
            assertFalse(allowed(row.copy(spec=item.spec.copy(version="2.0.0")),false))
        } finally {dir.deleteRecursively()}
    }

    @Test fun updatesOnlyFromOriginalFreshCatalog() {
        val folder=Files.createTempDirectory("market-policy").toFile()
        try {
            val source=Marketplace.DEFAULT
            val item=Marketplace.parse(source,data).single()
            val installed=Installed("a".repeat(64),origin=source,catalog=true)
            val row=PluginRow(item.spec.copy(version="0.9.0"),installed,me.rerere.mod.runtime.Identity(item.spec.id,"b".repeat(64)))
            val market=Marketplace(folder){data}
            val result=CatalogResult(listOf(item),false)
            fun list(v:Installed,from:CatalogResult=result)=market.updateList(LibraryState(listOf(row.copy(version=v))),source,from)
            assertEquals(item,list(installed).single())
            assertTrue(list(installed.copy(pinned=true)).isEmpty())
            assertTrue(list(installed.copy(origin="other/repo")).isEmpty())
            assertTrue(list(installed.copy(catalog=false)).isEmpty())
            assertTrue(list(installed,result.copy(cached=true)).isEmpty())
            assertTrue(list(installed,result.copy(listings=listOf(item.copy(spec=item.spec.copy(api=999))))).isEmpty())
            assertEquals(item,market.update(row))
            assertTrue(runCatching {Marketplace(folder){error("offline")}.update(row)}.isFailure)
        } finally {folder.deleteRecursively()}
    }
}
