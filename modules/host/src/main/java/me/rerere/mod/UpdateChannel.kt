package me.rerere.mod

object UpdateChannel {
    private const val releases = "https://github.com/AgonyTany/RikkaHub-Mod/releases"
    const val feed = "$releases/latest/download/original.json"

    fun validate(version: String, name: String, url: String) {
        require(version.matches(Regex("[0-9]+([.][0-9]+){3}")))
        val expected = "RikkaHub-Mod-$version-arm64-v8a.apk"
        require(name == expected && url == "$releases/download/v$version/$expected")
    }
}
