package fixture

import java.io.File
import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

fun main(args: Array<String>) {
    require(args.size >= 2)
    val list = File(args[0]).readLines().filter { it.isNotBlank() }
    val wanted = list.toSet()
    require(wanted.size == list.size && wanted.isNotEmpty())
    val started = mutableListOf<String>()
    val ended = mutableListOf<String>()
    val failures = mutableListOf<String>()
    fun id(d: Description) = "${d.className}.${d.methodName}"
    val core = JUnitCore()
    core.addListener(object : RunListener() {
        override fun testStarted(description: Description) { started.add(id(description)) }
        override fun testFinished(description: Description) { ended.add(id(description)) }
        override fun testFailure(failure: Failure) {
            failures.add(id(failure.description))
            System.err.println(failure.trace)
        }
        override fun testAssumptionFailure(failure: Failure) { failures.add(id(failure.description)) }
        override fun testIgnored(description: Description) { failures.add(id(description)) }
    })
    val result=core.run(*args.drop(1).map { Class.forName(it) }.toTypedArray())
    check(result.wasSuccessful() && result.ignoreCount==0 && failures.isEmpty() && result.runCount==wanted.size &&
            started.size==wanted.size && ended.size==wanted.size && started.toSet()==wanted && ended.toSet()==wanted) {
        "Supplemental fixture identity mismatch/failure: started=${started.size}, finished=${ended.size}, failures=$failures, missing=${wanted-started.toSet()}, unexpected=${started.toSet()-wanted}"
    }
    for (case in ended.sorted()) println("SUPPLEMENTAL CASE PASS $case")
    println("SUPPLEMENTAL PASS: ${wanted.size} exact synthetic source-slice identities, not Android device tests")
}
