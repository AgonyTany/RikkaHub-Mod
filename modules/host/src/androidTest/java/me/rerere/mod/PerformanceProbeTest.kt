package me.rerere.mod

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlin.math.ceil
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.*
import org.junit.Test

/** Diagnostic timings on the device; correctness is the gate, never an absolute wall-clock threshold. */
class PerformanceProbeTest {
    private suspend fun <T> measure(label:String,warmup:Int,repetitions:Int,expected:T,operation:suspend ()->T) {
        repeat(warmup) { assertEquals(expected,operation()) }
        val times=List(repetitions) {
            val start=System.nanoTime()
            val result=operation()
            val end=System.nanoTime()
            assertEquals(expected,result)
            (end-start)/1_000_000.0
        }.sorted()
        val median=times[times.size/2]
        val p95=times[(ceil(times.size*0.95).toInt()-1).coerceAtLeast(0)]
        Log.i("RikkaPerf","$label warmup=$warmup samples=$repetitions median_ms=$median p95_ms=$p95")
    }

    @Test fun offlineVmAndCatalogDiagnostics() = runBlocking<Unit> {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        val dir=Files.createTempDirectory(app.cacheDir.toPath(),"perf-probe").toFile()
        val registry=PluginRegistry()
        val runtime=ScriptRuntime(app,registry)
        val before=runtime.permissions.snapshot()
        val library=PluginLibrary(File(dir,"plugins"),registry,runtime)
        try {
            runtime.permissions.replace(Policy())
            val bytes=inst.context.assets.open("sdk/text-count.zip").use {it.bounded(PluginPackage.MAX)}
            library.install(bytes)
            val row=library.state.value.rows.single()
            assertFalse(row.version.enabled)
            library.toggle(row.spec.id,true)
            val entry=registry.catalog().chatTools().single()
            val data=buildJsonObject {put("input","山 🌿\nA")}.toString()
            measure("isolated-vm-text-count",2,7,Outcome.Success(JsonPrimitive("Code points: 5; Non-whitespace: 3").toString())) {
                runtime.invoke(entry,data)
            }

            // 64 active tool descriptors; no handlers are run while enumerating.
            val registrations=List(64) { i->Registration("probe.p$i",Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD,
                priority=i%4,description="Probe $i"),1) }
            val selected=registrations.mapTo(linkedSetOf()) {it.id}
            val snapshot=Catalog(emptyList(),registrations)
            fun plan()=ExtensionPlan(snapshot,CallScope("probe","offline",null),selected) {_,_->error("Unexpected handler")}
            val warmed=plan();val expected=warmed.tools(emptySet())
            assertEquals(64,expected.size)
            assertEquals(64,expected.map {it.wireName}.toSet().size)
            val collision=setOf(expected.first().wireName)
            measure("64-tools-cold-plan-and-enumerate",5,11,expected) {plan().tools(emptySet())}
            measure("64-tools-warm-collision-filter",5,11,expected.drop(1)) {warmed.tools(collision)}

            // Offline catalog and list selection use actual parser and update policy.
            val repo=Marketplace.DEFAULT
            val market=Marketplace(File(dir,"market")) {error("Performance probe must never fetch")}
            val specs=List(256) { i->PluginManifest("probe.market.p$i","Catalog $i","2.0.0",Category.TOOL,PLUGIN_API,
                permissions=listOf(Access.RUN.key),contributions=listOf(Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD))) }
            val bytesCatalog=buildJsonObject {
                put("schema",1);putJsonArray("plugins") {
                    specs.forEach {spec->addJsonObject {
                        put("manifest",Json.encodeToJsonElement(PluginManifest.serializer(),spec));put("tag","v2.0.0")
                        put("sha256","0".repeat(64));put("author","Offline fixture");put("changes","Timing fixture")
                    }}
                }
            }.toString().toByteArray()
            val state=LibraryState(specs.take(128).mapIndexed { i,spec->
                PluginRow(spec.copy(version="1.0.0"),Installed("0".repeat(64),origin=repo,pinned=i%2!=0,catalog=true),Identity(spec.id,"0".repeat(64)))
            })
            val catalog=Marketplace.parse(repo,bytesCatalog)
            assertEquals(256,catalog.size)
            val updates=specs.take(128).filterIndexed {index,_->index%2==0}.map {it.id}
            assertEquals(64,updates.size)
            measure("256-market-catalog-parse",3,9,specs.map {it.id}) {Marketplace.parse(repo,bytesCatalog).map {it.spec.id}}
            measure("128-installed-256-market-updates",5,11,updates) {market.updateList(state,repo,CatalogResult(catalog,false)).map {it.spec.id}}
            assertTrue(market.updateList(state,repo,CatalogResult(catalog,true)).isEmpty())
            library.remove(row.spec.id)
            assertEquals(Outcome.Failure(Fault.INACTIVE),runtime.invoke(entry,data))
        } finally {
            try {registry.disableAll()} finally {
                try {runtime.permissions.replace(before)} finally {dir.deleteRecursively()}
            }
        }
    }
}
