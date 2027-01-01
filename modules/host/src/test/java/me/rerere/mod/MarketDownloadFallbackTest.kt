package me.rerere.mod

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real GitHub transport URLs + actual catalog/package validation, ordinary synthetic HTTP only. */
class MarketDownloadFallbackTest {
    private val index=checkNotNull(javaClass.getResourceAsStream("/market/index.json")).use{it.readBytes()}
    private val manifest=Json.parseToJsonElement(index.decodeToString()).jsonObject.getValue("plugins").jsonArray.single()
        .jsonObject.getValue("manifest").toString()
    private val zip=ByteArrayOutputStream().also { buffer ->
        ZipOutputStream(buffer).use { out ->
            out.putNextEntry(ZipEntry("plugin.json"));out.write(manifest.toByteArray());out.closeEntry()
            out.putNextEntry(ZipEntry("scripts/count.js"));out.write("x=>x".toByteArray());out.closeEntry()
        }
    }.toByteArray()
    private val listing=Marketplace.parse(Marketplace.DEFAULT,index).single().copy(sha=zip.digest())
    private val repo=listing.repo
    private val tag=listing.tag
    private val api="https://api.github.com/repos/$repo/releases/tags/$tag"
    private val asset="https://github.com/$repo/releases/download/$tag/package.zip"
    private val mirror="https://cdn.jsdelivr.net/gh/$repo@main/packages/$tag.zip"
    private fun metadata(digest:String=zip.digest(),url:String=asset,tagName:String=tag):ByteArray =
        """{"tag_name":"$tagName","assets":[{"name":"package.zip","browser_download_url":"$url","digest":"sha256:$digest"}]}""".toByteArray()

    private class Rig(private val answer:(String)->Pair<Int,ByteArray>):AutoCloseable {
        val calls=CopyOnWriteArrayList<String>()
        val client=OkHttpClient.Builder().followRedirects(false).dns(Dns{error("External DNS forbidden")})
            .addInterceptor { chain ->
                val u=chain.request().url.toString();calls+=u
                val (code,bytes)=answer(u)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("fixture").body(bytes.toResponseBody()).build()
            }.build()
        override fun close() {client.dispatcher.cancelAll();client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }

    @Test fun primaryHttp403404503FallsBackToExistingVerifiedMirror() {
        val failures=mutableListOf<Int>()
        for(code in listOf(403,404,503)) {
            Rig { u -> when(u) {
                api -> code to "unavailable".toByteArray()
                mirror -> 200 to zip
                else -> error("unexpected route $u")
            }}.use {rig->
                val result=runCatching{listing.download(rig.client)}
                println("MARKET_HTTP status=$code primaryMirrorCalls=${rig.calls} success=${result.isSuccess}")
                if (result.isFailure || !zip.contentEquals(result.getOrNull() ?: byteArrayOf()) || rig.calls.toList()!=listOf(api,mirror)) failures+=code
            }
        }
        assertTrue("Recoverable primary HTTP failed without original mirror: $failures",failures.isEmpty())
    }

    @Test fun primaryAssetHttpFailureAlsoFallsBackToHistoryMatchedMirror() {
        Rig {u->when(u) {
            api -> 200 to metadata()
            asset -> 503 to "unavailable".toByteArray()
            mirror -> 200 to zip
            else -> error("unexpected route $u")
        }}.use {rig->
            assertArrayEquals(zip,listing.download(rig.client))
            assertEquals(listOf(api,asset,mirror),rig.calls.toList())
        }
    }

    @Test fun socketIOExceptionPreservesExistingFallbackAndHealthyPrimaryDoesNotUseMirror() {
        Rig{u->if(u==api) throw IOException("fixture network down") else if(u==mirror) 200 to zip else error(u)}.use {rig->
            assertArrayEquals(zip,listing.download(rig.client));assertEquals(listOf(api,mirror),rig.calls.toList())
        }
        Rig{u->if(u==api) 200 to metadata() else if(u==asset) 200 to zip else error(u)}.use {rig->
            assertArrayEquals(zip,listing.download(rig.client));assertEquals(listOf(api,asset),rig.calls.toList())
        }
    }

    @Test fun wrongPrimaryDigestAndWrongCatalogIdentityNeverFallBack() {
        Rig {u->when(u) {
            api -> 200 to metadata(digest="0".repeat(64))
            asset -> 200 to zip
            mirror -> error("digest mismatch must not fall back")
            else -> error(u)
        }}.use {rig->
            assertThrows(IllegalArgumentException::class.java){listing.download(rig.client)}
            assertEquals(listOf(api,asset),rig.calls.toList())
        }
        Rig{u->if(u==api) 200 to metadata() else if(u==asset) 200 to zip else error(u)}.use {rig->
            assertThrows(IllegalArgumentException::class.java){listing.copy(spec=listing.spec.copy(version="9.9.0")).download(rig.client)}
            assertEquals(listOf(api,asset),rig.calls.toList())
        }
    }

    @Test fun invalidMetadataSourceTagOrMirrorBytesAreNotAcceptedAsValidPackage() {
        Rig{u->if(u==api) 200 to metadata(url="https://github.com/other/repo/releases/download/$tag/package.zip") else error(u)}.use {rig->
            assertThrows(IllegalArgumentException::class.java){listing.download(rig.client)}
            assertEquals(listOf(api),rig.calls.toList())
        }
        Rig{u->if(u==api) 200 to "not release JSON".toByteArray() else error(u)}.use {rig->
            assertTrue(runCatching{listing.download(rig.client)}.isFailure)
            assertEquals(listOf(api),rig.calls.toList())
        }
        Rig{u->if(u==api) 403 to byteArrayOf() else if(u==mirror) 200 to byteArrayOf(1) else error(u)}.use {rig->
            assertTrue(runCatching{listing.download(rig.client)}.isFailure)
            assertEquals(listOf(api,mirror),rig.calls.toList())
        }
        Rig{u->error("Invalid source/tag must fail before requests: $u")}.use {rig->
            assertThrows(IllegalArgumentException::class.java){listing.copy(tag="../bad").download(rig.client)}
            assertThrows(IllegalArgumentException::class.java){listing.copy(repo="bad/../repo").download(rig.client)}
            assertTrue(rig.calls.isEmpty())
        }
    }
}
