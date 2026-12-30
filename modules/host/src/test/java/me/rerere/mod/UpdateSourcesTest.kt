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
    @Test fun allUnavailable() {
        assertThrows(java.io.IOException::class.java) { runBlocking { UpdateSources.read({"<html>"}) {it} } }
    }
}
