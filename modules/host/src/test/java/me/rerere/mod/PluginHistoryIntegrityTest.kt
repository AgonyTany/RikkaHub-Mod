package me.rerere.mod

import org.junit.Assert.*
import org.junit.Test

class PluginHistoryIntegrityTest {
    @Test fun corruptHistoryMetadataIsRejectedBeforeActivation() {
        val active="a".repeat(64)
        val previous="b".repeat(64)
        assertEquals(previous,Installed(active,previous).previous)
        assertNull(Installed(active).previous)
        assertThrows(IllegalArgumentException::class.java) {Installed("damaged")}
        assertThrows(IllegalArgumentException::class.java) {Installed(active,"damaged")}
        assertThrows(IllegalArgumentException::class.java) {Installed(active,active)}
    }
}
