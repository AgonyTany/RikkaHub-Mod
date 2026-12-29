package me.rerere.mod

import org.junit.Test
import org.junit.Assert.assertThrows

class UpdateChannelTest {
    @Test fun releaseBoundary() {
        val version = "3.4.1.4"
        val file = "RikkaHub-Mod-$version-arm64-v8a.apk"
        val url = "https://github.com/AgonyTany/RikkaHub-Mod/releases/download/v$version/$file"
        UpdateChannel.validate(version, file, url)
        for (bad in listOf(url + "?redirect=1", url.replace("AgonyTany", "other"), url.replace("v3", "v4"))) {
            assertThrows(IllegalArgumentException::class.java) { UpdateChannel.validate(version, file, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { UpdateChannel.validate("3.4.1", file, url) }
    }
}
