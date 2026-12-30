package me.rerere.mod

import org.junit.Assert.*
import org.junit.Test

class QuickExtensionTest {
    private val tabs=listOf("quick","prompt","book","skills","plugins")
    @Test fun forwardCompatibleOrder() {
        assertEquals(tabs,tabOrder(tabs,emptyList()))
        assertEquals(listOf("skills","quick","prompt","book","plugins"),tabOrder(tabs,listOf("gone","skills","skills")))
    }
    @Test fun preservesStableKeys() {
        val moved=moveTab(tabs,4,0)
        assertEquals("plugins",moved.first())
        assertEquals(tabs,moveTab(moved,0,4))
        assertSame(tabs,moveTab(tabs,-1,4))
    }
}
