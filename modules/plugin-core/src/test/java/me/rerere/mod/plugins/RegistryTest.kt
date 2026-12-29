package me.rerere.mod.plugins

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RegistryTest {
    private val registry = PluginRegistry()
    private val log = mutableListOf<String>()
    private val tool = Contribution("run",Kind.CHAT_TOOL,Invocation.LOAD)
    private val ui = Contribution("view",Kind.UI,slot=UiSlot.INPUT)
    private fun spec(id: String, vararg deps: String) = PluginManifest(
        id, "Same Name", "1.0.0", Category.TOOL, PLUGIN_API,
        dependencies = deps.associateWith { "1.0.0" }, contributions = listOf(tool)
    )
    private fun add(m: PluginManifest, action: (PluginContext) -> Unit = {}) {
        registry.install(m) {
            log.add("new:${m.id}")
            object : Plugin {
                override fun start(context: PluginContext) {
                    context.onDispose { log.add("first:${m.id}") }
                    context.onDispose { log.add("last:${m.id}") }
                    m.contributions.forEach { context.register(it.key,object : Binding {}) }
                    action(context)
                }
                override fun stop() { log.add("stop:${m.id}") }
            }
        }
    }
    private fun state(id: String) = registry.catalog().plugins.first { it.manifest.id == id }.state

    @Test fun lazyIdempotentAndFresh() {
        add(spec("a"))
        assertTrue(log.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { add(spec("a")) }
        registry.enable("a")
        val old = registry.catalog().entries.single()
        assertNotNull(registry.resolve(old))
        registry.enable("a")
        registry.disable("a")
        registry.disable("a")
        assertEquals(listOf("new:a","stop:a","last:a","first:a"),log)
        registry.enable("a")
        assertNull(registry.resolve(old))
        registry.uninstall("a")
        assertTrue(registry.catalog().plugins.isEmpty())
    }
    @Test fun mixedPluginOnlyOffersExplicitTools() {
        add(spec("b").copy(category=Category.APPEARANCE,contributions=listOf(ui)))
        add(spec("a").copy(category=Category.FUNCTION,contributions=listOf(ui,tool)))
        add(spec("c").copy(contributions=listOf(tool.copy(priority=5))))
        registry.enableAll(setOf("a","b","c"))
        assertEquals(listOf("c:run","a:run"),registry.catalog().chatTools().map { it.id })
        assertEquals(4,registry.catalog().entries.size)
    }
    @Test fun dependenciesMustBeExplicitAndStopInReverse() {
        add(spec("a","b")); add(spec("b","c")); add(spec("c")); add(spec("d"))
        assertThrows(IllegalArgumentException::class.java) { registry.enable("a") }
        registry.enableAll(setOf("a","b","c","d"))
        registry.disable("c")
        assertEquals(listOf("stop:a","stop:b","stop:c"),log.filter { it.startsWith("stop:") })
        assertEquals("d", registry.catalog().entries.single().owner)
    }
    @Test fun preflightRejectsInvalidGraphWithoutStarting() {
        add(spec("a","b"));add(spec("b","a"));add(spec("x","absent"))
        add(spec("y").copy(dependencies=mapOf("a" to "2.0.0")))
        listOf(setOf("a","b"),setOf("x"),setOf("y")).forEach { ids ->
            assertThrows(IllegalArgumentException::class.java) { registry.enableAll(ids) }
        }
        assertTrue(log.isEmpty())
    }
    @Test fun failedStartDoesNotLeak() {
        add(spec("stable")); registry.enable("stable")
        add(spec("a")); add(spec("b","a")) {
            assertEquals("stable",registry.catalog().entries.single().owner)
            error("start")
        }
        assertThrows(IllegalStateException::class.java) { registry.enableAll(setOf("a","b")) }
        assertEquals(PluginState.FAILED,state("b"))
        assertEquals(PluginState.DISABLED,state("a"))
        assertEquals("stable",registry.catalog().entries.single().owner)
        assertEquals(listOf("stop:b","stop:a"),log.filter { it.startsWith("stop:") })
    }
    @Test fun failedCleanupDoesNotBlockOtherPlugins() {
        add(spec("a")); add(spec("b")) { ctx ->
            ctx.onDispose {
                check(registry.catalog().entries.isEmpty())
                error("cleanup")
            }
        }
        registry.enableAll(setOf("a","b"))
        val e = assertThrows(IllegalStateException::class.java) { registry.disableAll() }
        assertEquals("cleanup",e.suppressed.single().message)
        assertEquals(PluginState.FAILED,state("b"))
        assertTrue(log.containsAll(listOf("first:b","first:a")))
    }
    @Test fun closedScopeAndNestedWritesRejected() {
        lateinit var stale: PluginContext
        add(spec("a")) { ctx -> stale = ctx; assertThrows(IllegalStateException::class.java) { registry.disableAll() } }
        registry.enable("a")
        assertThrows(IllegalStateException::class.java) { stale.onDispose {} }
        assertThrows(IllegalStateException::class.java) { stale.register("other",object : Binding {}) }
    }
    @Test fun invalidRegistrationsRejected() {
        add(spec("a")) { it.register("run",object : Binding {}) }
        add(spec("b")) { it.register("undeclared",object : Binding {}) }
        registry.install(spec("c")) { object : Plugin { override fun start(context: PluginContext) {} } }
        listOf("a","b","c").forEach { id ->
            assertThrows(IllegalStateException::class.java) { registry.enable(id) }
        }
        assertTrue(registry.catalog().entries.isEmpty())
    }
    @Test fun racingWritesDoNotPublishPartialState() {
        val ready=CountDownLatch(1); val finish=CountDownLatch(1)
        add(spec("a")) { ready.countDown();check(finish.await(10,TimeUnit.SECONDS)) }
        val worker=thread { registry.enable("a") }
        try {
            assertTrue(ready.await(5,TimeUnit.SECONDS))
            assertTrue(registry.catalog().entries.isEmpty())
            assertThrows(IllegalStateException::class.java) { registry.disableAll() }
        } finally { finish.countDown();worker.join(10000) }
        assertEquals(PluginState.ACTIVE,state("a"))
    }
}
