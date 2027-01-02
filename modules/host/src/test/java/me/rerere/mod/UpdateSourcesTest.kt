package me.rerere.mod

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*

class UpdateSourcesTest {
    private val name="RikkaHub-Mod-3.5.0.5-arm64-v8a.apk"
    private val url="https://github.com/AgonyTany/RikkaHub-Mod/releases/download/v3.5.0.5/$name"
    private val api="""{"tag_name":"v3.5.0.5","draft":false,"prerelease":false,"body":"notes","published_at":"2026-12-30T01:40:00Z","assets":[{"name":"$name","state":"uploaded","size":9999,"browser_download_url":"$url"}]}"""
    private val feed="""{"version":"3.5.0.5","publishedAt":"2026-12-30T01:40:00Z","downloads":[{"name":"$name","url":"$url"}]}"""
    // Independent wire expectations: route order and the fifth literal must not be
    // derived from the production list or the production proxy constant.
    private val routes=listOf(
        "https://api.github.com/repos/AgonyTany/RikkaHub-Mod/releases/latest",
        "https://github.com/AgonyTany/RikkaHub-Mod/releases/latest/download/original.json",
        "https://raw.githubusercontent.com/AgonyTany/RikkaHub-Mod/updates/original.json",
        "https://cdn.jsdelivr.net/gh/AgonyTany/RikkaHub-Mod@updates/original.json",
        "https://ghproxy.net/https://raw.githubusercontent.com/AgonyTany/RikkaHub-Mod/updates/original.json",
    )
    @Test fun singleRequest() = runBlocking {
        var calls=0
        val out=UpdateSources.read({ calls++;api }) {Json.parseToJsonElement(it).jsonObject}
        assertEquals(1,calls);assertEquals("notes",out.getValue("changelog").jsonPrimitive.content)
    }
    @Test fun badApiAndRedirectBlocked() = runBlocking {
        var calls=0
        val out=UpdateSources.read({ url -> calls++;when(url) {
            UpdateSources.api -> api.replace("AgonyTany","someone")
            UpdateChannel.feed -> throw java.io.IOException("timeout")
            else -> feed
        } }) { it }
        assertEquals(3,calls);assertEquals(feed,out)
    }
    @Test fun cancellationStopsFallbackImmediately() {
        for (cancelAt in routes.indices) {
            val calls=mutableListOf<String>()
            val cancellation=kotlinx.coroutines.CancellationException("fixture cancelled")
            val failure=assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                runBlocking {
                    UpdateSources.read({ source->
                        calls.add(source)
                        if(source==routes[cancelAt]) throw cancellation
                        throw java.io.IOException("fixture unavailable")
                    }) { fail("Cancelled sequence must not parse") }
                }
            }
            assertEquals(cancellation.message,failure.message)
            assertEquals(routes.take(cancelAt+1),calls)
        }
    }
    @Test fun badTimestampAndMultipleAssetsFallThroughWithoutParsing() = runBlocking {
        var calls=0;var parses=0
        val result=UpdateSources.read({ source->
            calls++
            when(source) {
                UpdateSources.api->api.replace("2026-12-30T01:40:00Z","invalid-time")
                UpdateChannel.feed->feed.replace("]}"," ,{\"name\":\"$name\",\"url\":\"$url\"}]}")
                UpdateSources.rawFeed->feed
                else->error("Valid raw feed should end fallback")
            }
        }) {text->parses++;Json.parseToJsonElement(text).jsonObject}
        assertEquals(3,calls);assertEquals(1,parses)
        assertEquals("3.5.0.5",result.getValue("version").jsonPrimitive.content)
    }
    @Test fun allUnavailable() {
        val calls=mutableListOf<String>()
        assertThrows(java.io.IOException::class.java) {
            runBlocking { UpdateSources.read({ source->calls.add(source);"<html>" }) { _-> } }
        }
        assertEquals(routes,calls)
        calls.clear()
        val unavailable=assertThrows(java.io.IOException::class.java) {
            runBlocking {
                UpdateSources.read({ source->calls.add(source);throw java.io.IOException(source) }) { _-> }
            }
        }
        assertEquals(routes,calls)
        assertEquals(routes.last(),generateSequence(unavailable as Throwable){it.cause}.last().message)
    }

    @Test fun stopsAtFirstValidMetadataInExactOrder() = runBlocking {
        for (availableAt in routes.indices) {
            val calls=mutableListOf<String>()
            var parses=0
            val outcome=UpdateSources.read({ source->
                calls.add(source)
                if(source!=routes[availableAt]) throw java.io.IOException("fixture unavailable")
                if(availableAt==0) api else feed
            }) { text->parses++;Json.parseToJsonElement(text).jsonObject }
            assertEquals(routes.take(availableAt+1),calls)
            assertEquals(1,parses)
            assertEquals("3.5.0.5",outcome.getValue("version").jsonPrimitive.content)
            val download=outcome.getValue("downloads").jsonArray.single().jsonObject
            assertEquals(name,download.getValue("name").jsonPrimitive.content)
            assertEquals(url,download.getValue("url").jsonPrimitive.content)
        }
    }

    @Test fun invalidFifthMetadataOrTypedParseDoesNotSucceed() {
        // These are literal local metadata fixtures, never requested or downloaded.
        for (invalid in listOf("<html>",feed.replace("2026-12-30T01:40:00Z","invalid-time"),
                feed.replace(name,"different.apk"),feed.replace(url,"https://example.invalid/fixture.apk"),
                feed.replace("3.5.0.5","wrong-version"),
                feed.replace("]}", """,{"name":"$name","url":"$url"}]}"""))) {
            val calls=mutableListOf<String>()
            var parses=0
            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    UpdateSources.read({ source->
                        calls.add(source)
                        if(source==routes.last()) invalid else throw java.io.IOException("fixture unavailable")
                    }) { _->parses++ }
                }
            }
            assertEquals(routes,calls)
            assertEquals(0,parses)
        }
        val calls=mutableListOf<String>()
        var parses=0
        val failure=assertThrows(java.io.IOException::class.java) {
            runBlocking {
                UpdateSources.read({ source->
                    calls.add(source)
                    if(source==routes.last()) feed else throw java.io.IOException("fixture unavailable")
                }) {
                    parses++
                    throw IllegalStateException("fixture typed metadata mismatch")
                }
            }
        }
        assertEquals(routes,calls)
        assertEquals(1,parses)
        assertEquals("fixture typed metadata mismatch",generateSequence(failure as Throwable){it.cause}.last().message)
    }
}
