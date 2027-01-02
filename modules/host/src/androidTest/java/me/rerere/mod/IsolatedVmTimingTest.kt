package me.rerere.mod

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.mod.plugins.*
import me.rerere.mod.runtime.*
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test-only observer of the real isolated SDK text-count call. No worker or wire changes. */
class IsolatedVmTimingTest {
    private companion object {
        const val GROUPS = 3
        const val WARMUPS = 2
        const val LATER = 7
        const val MISSING = Long.MIN_VALUE
        const val TAG = "RikkaPerf"
    }

    private class Sample(val group: Int, val index: Int) {
        @Volatile var invokeStart = MISSING
        @Volatile var bindStart = MISSING
        @Volatile var bindReturn = MISSING
        @Volatile var bindAccepted = false
        @Volatile var connectedCallbacks = 0
        @Volatile var connectedStart = MISSING
        @Volatile var connectedReturn = MISSING
        @Volatile var unbindStart = MISSING
        @Volatile var unbindReturn = MISSING
        @Volatile var unbindCompleted = false
        @Volatile var invokeReturn = MISSING

        fun line(): String {
            val points = listOf(invokeStart, bindStart, connectedStart, connectedReturn,
                unbindStart, unbindReturn, invokeReturn)
            check(points.none { it == MISSING } && bindReturn != MISSING) { "O7 missing boundary" }
            check(connectedCallbacks == 1 && bindAccepted && unbindCompleted) { "O7 incomplete transport" }
            check(points.zipWithNext().all { (start, end) -> end >= start }) { "O7 invalid boundary order" }
            // The asynchronous callback can overlap the bind API call. Never add this
            // independent duration to the contiguous intervals below.
            check(bindReturn in bindStart..unbindStart) { "O7 invalid bind return" }
            val phase = when {
                index == 0 -> "first"
                index <= WARMUPS -> "warmup"
                else -> "later"
            }
            return "o7-diagnostic sample group=$group index=$index phase=$phase " +
                "pre_bind_ns=${bindStart - invokeStart} " +
                "bind_to_connected_ns=${connectedStart - bindStart} " +
                "connected_callback_ns=${connectedReturn - connectedStart} " +
                "callback_return_to_unbind_ns=${unbindStart - connectedReturn} " +
                "unbind_call_ns=${unbindReturn - unbindStart} " +
                "post_unbind_ns=${invokeReturn - unbindReturn} " +
                "total_ns=${invokeReturn - invokeStart} " +
                "bind_api_ns=${bindReturn - bindStart} result_correct=true"
        }
    }

    /** Keep the actual application ContextImpl for bind/unbind and callback execution.
     * The test supplies fresh policy storage; no real or previously saved policy is read. */
    private class TimingContext(base: Context, root: File) : ContextWrapper(base.applicationContext) {
        private val policy = File(root, "policy")
        private val markers = File(root, "no-backup")
        private val lock = Any()
        private var active: Sample? = null
        private var connection: Pair<ServiceConnection, ServiceConnection>? = null

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = policy
        override fun getNoBackupFilesDir(): File = markers

        init {
            check(policy.mkdir() && markers.mkdir()) { "O7 fixture directories" }
        }

        fun begin(sample: Sample) = synchronized(lock) {
            check(active == null && connection == null) { "O7 overlapping fixture" }
            active = sample
        }

        fun end(sample: Sample) = synchronized(lock) {
            check(active === sample && connection == null) { "O7 unfinished binding" }
            active = null
        }

        override fun bindService(intent: Intent, original: ServiceConnection, flags: Int): Boolean {
            // Observe only the same isolated service and flags used by IsolatedEngine.
            check(intent.component?.className == ScriptService::class.java.name &&
                flags == Context.BIND_AUTO_CREATE) { "O7 unexpected binding" }
            val sample = synchronized(lock) { checkNotNull(active) }
            val observer = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    sample.connectedCallbacks++
                    sample.connectedStart = System.nanoTime()
                    try { original.onServiceConnected(name, binder) }
                    finally { sample.connectedReturn = System.nanoTime() }
                }
                override fun onServiceDisconnected(name: ComponentName) = original.onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = original.onNullBinding(name)
                override fun onBindingDied(name: ComponentName) = original.onBindingDied(name)
            }
            synchronized(lock) {
                check(connection == null && sample.bindStart == MISSING) { "O7 extra binding" }
                connection = original to observer
            }
            sample.bindStart = System.nanoTime()
            try { return super.bindService(intent, observer, flags).also { sample.bindAccepted = it } }
            finally { sample.bindReturn = System.nanoTime() }
        }

        override fun unbindService(original: ServiceConnection) {
            val (sample, observer) = synchronized(lock) {
                val pair = checkNotNull(connection)
                check(pair.first === original) { "O7 unexpected unbind" }
                val current = checkNotNull(active)
                connection = null
                current to pair.second
            }
            sample.unbindStart = System.nanoTime()
            try { super.unbindService(observer); sample.unbindCompleted = true }
            finally { sample.unbindReturn = System.nanoTime() }
        }
    }

    @Test fun isolatedSdkTextCountBoundaryDiagnostics() = runBlocking<Unit> {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        // Exact same SDK-generated fixture, tiny synthetic input and result as the old probe.
        val bytes = inst.context.assets.open("sdk/text-count.zip").use { it.bounded(PluginPackage.MAX) }
        val input = buildJsonObject { put("input", "山 🌿\nA") }.toString()
        val expected = Outcome.Success(JsonPrimitive("Code points: 5; Non-whitespace: 3").toString())
        val rows = mutableListOf<String>()
        repeat(GROUPS) { group ->
            val root = Files.createTempDirectory(app.cacheDir.toPath(), "o7-timing").toFile()
            try {
                val timed = TimingContext(app, root)
                val registry = PluginRegistry()
                val runtime = ScriptRuntime(timed, registry)
                try {
                    runtime.permissions.replace(Policy())
                    val library = PluginLibrary(File(root, "plugins"), registry, runtime)
                    library.install(bytes)
                    val row = library.state.value.rows.single()
                    assertTrue("O7 fixture identity", row.spec.id == "example.sdk.text-count" && !row.version.enabled)
                    library.toggle(row.spec.id, true)
                    val entry = registry.catalog().chatTools().single()
                    repeat(1 + WARMUPS + LATER) { index ->
                        val sample = Sample(group + 1, index)
                        timed.begin(sample)
                        val actual = try {
                            sample.invokeStart = System.nanoTime()
                            runtime.invoke(entry, input).also { sample.invokeReturn = System.nanoTime() }
                        } finally { timed.end(sample) }
                        // Log no result body, input, declaration or script. Correctness is still checked.
                        assertTrue("O7 SDK text-count result mismatch", actual == expected)
                        rows += sample.line()
                    }
                } finally { registry.disableAll() }
            } finally { check(root.deleteRecursively()) { "O7 fixture cleanup" } }
        }
        check(rows.size == GROUPS * (1 + WARMUPS + LATER))
        val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().let {
            if (it in setOf("x86", "x86_64", "armeabi-v7a", "arm64-v8a", "riscv64")) it else "other"
        }
        Log.i(TAG, "o7-diagnostic env api=${Build.VERSION.SDK_INT} primary_abi=$primaryAbi " +
            "process64=${Process.is64Bit()} processors=${java.lang.Runtime.getRuntime().availableProcessors()} " +
            "groups=$GROUPS first_per_group=1 warmups_per_group=$WARMUPS later_per_group=$LATER clock=monotonic_ns")
        rows.forEach { Log.i(TAG, it) }
    }
}
