package me.rerere.mod

import org.junit.Assert.*
import org.junit.Test

class PluginHostTest {
    @Test fun defaultIsEmptyAndStable() {
        assertSame(PluginHost.registry, PluginHost.registry)
        assertTrue(PluginHost.registry.catalog().plugins.isEmpty())
    }
}
