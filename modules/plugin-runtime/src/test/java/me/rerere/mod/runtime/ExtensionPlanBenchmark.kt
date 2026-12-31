package me.rerere.mod.runtime

import me.rerere.mod.plugins.*
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.ceil

private fun wire(id:String):String = "plugin_" + MessageDigest.getInstance("SHA-256")
    .digest(id.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

class ExtensionPlanEnumerationTest {
    @Test fun repeatedEnumerationPreservesPriorityNamesAndCollisions() {
        val owner="fixture.count"
        val named=Registration(owner,Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD,priority=4),2)
        val explicit=Registration("fixture.text",Contribution("text",Kind.CHAT_TOOL,Invocation.DIRECT,description="Explicit"),1)
        val excluded=Registration("fixture.other",Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD),1)
        val hook=Registration(owner,Contribution("hook",Kind.HOOK,hook=HookPoint.USER_TEXT),2)
        val manifest=PluginManifest(owner,"Named", "1.0.0",Category.TOOL,PLUGIN_API,contributions=listOf(named.spec,hook.spec))
        val plan=ExtensionPlan(Catalog(listOf(PluginStatus(manifest,PluginState.ACTIVE)),listOf(explicit,hook,named,named,excluded)),
            CallScope("a","c",null),setOf(named.id,explicit.id,hook.id)) {_,_->error("Enumeration must not execute")}
        val expected=listOf(ToolDescriptor(named,wire(named.id),"Named"),ToolDescriptor(explicit,wire(explicit.id),"Explicit"))
        repeat(5) {
            assertEquals(expected,plan.tools(emptySet()))
            assertEquals(expected.drop(1),plan.tools(setOf(expected.first().wireName,"unrelated")))
            assertTrue(plan.tools(expected.mapTo(mutableSetOf()) {it.wireName}).isEmpty())
        }
        // The returned list is not the plan's internal state.
        (plan.tools(emptySet()) as? MutableList<ToolDescriptor>)?.clear()
        assertEquals(expected,plan.tools(emptySet()))
        // A replacement with the same plugin IDs gets a new immutable turn snapshot.
        val nextNamed=named.copy(generation=3)
        val nextExplicit=explicit.copy(generation=2,spec=explicit.spec.copy(description="Current explicit"))
        val next=ExtensionPlan(Catalog(listOf(PluginStatus(manifest.copy(name="Renamed"),PluginState.ACTIVE)),
            listOf(nextNamed,nextExplicit)),CallScope("a","next",null),setOf(nextNamed.id,nextExplicit.id)) {_,_->error("Stale selection must not execute")}
        assertEquals(listOf(ToolDescriptor(nextNamed,expected.first().wireName,"Renamed"),
            ToolDescriptor(nextExplicit,expected.last().wireName,"Current explicit")),next.tools(emptySet()))
        assertEquals(expected,plan.tools(emptySet()))
        assertEquals(Outcome.Failure(Fault.DENIED),kotlinx.coroutines.runBlocking { next.run(named,"{}") })
    }
}

/** Opt-in CPU-only benchmark. Not a device/VM execution or a timing-based CI assertion. */
object ExtensionPlanBenchmark {
    @Volatile private var sink=0
    private fun stat(samples:List<Double>,p:Double)=samples.sorted()[(ceil(samples.size*p).toInt()-1).coerceAtLeast(0)]
    @JvmStatic fun main(args:Array<String>) {
        val label=args.firstOrNull() ?: "current"
        for(count in listOf(16,64)) {
            val entries=List(count) { i->Registration("fixture.p$i",Contribution("main",Kind.CHAT_TOOL,Invocation.LOAD,
                priority=i%4,description="Text $i"),1) }
            val catalog=Catalog(emptyList(),entries)
            val selected=entries.mapTo(linkedSetOf()) { it.id }
            fun plan()=ExtensionPlan(catalog,CallScope("a","c",null),selected) {_,_->error("No execution")}
            val expected=entries.sortedWith(compareByDescending<Registration>{it.spec.priority}.thenBy{it.id})
                .map {ToolDescriptor(it,wire(it.id),checkNotNull(it.spec.description))}
            val occupied=setOf(expected.first().wireName,"native_tool")
            val warmed=plan()
            check(warmed.tools(emptySet())==expected && warmed.tools(occupied)==expected.drop(1))
            for(cold in listOf(true,false)) {
                fun batch(iterations:Int):Double {
                    val began=System.nanoTime()
                    var signature=0
                    repeat(iterations) { i->
                        val p=if(cold) plan() else warmed
                        val tools=p.tools(if(i%2==0) emptySet() else occupied)
                        signature+=tools.size+tools.first().wireName.length
                    }
                    val ended=System.nanoTime()
                    sink=signature
                    check(signature==iterations*(count+31)-iterations/2)
                    return (ended-began)/1_000_000.0/iterations
                }
                repeat(30) { batch(40) }
                val samples=List(11){batch(20)}
                check(plan().tools(emptySet())==expected && warmed.tools(occupied)==expected.drop(1))
                println("$label entries=$count cold=$cold n=${samples.size} median_ms=${stat(samples,0.5)} p95_ms=${stat(samples,0.95)}")
            }
        }
    }
}
