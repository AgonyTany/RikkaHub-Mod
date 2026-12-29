package me.rerere.mod.plugins

import java.util.concurrent.atomic.AtomicBoolean

enum class PluginState { DISABLED, ACTIVE, FAILED }
data class PluginStatus(val manifest: PluginManifest, val state: PluginState)
data class Registration(val owner: String, val spec: Contribution, val generation: Long) {
    val id: String get() = "$owner:${spec.key}"
}
data class Catalog(val plugins: List<PluginStatus>, val entries: List<Registration>) {
    fun chatTools() = entries.filter { it.spec.kind == Kind.CHAT_TOOL }
}

private fun PluginManifest.detached() = copy(
    dependencies = dependencies.toMap(), contributions = contributions.toList(), permissions = permissions.toList()
)

/** Register synchronously during start. Disposers run in reverse acquisition order, even on failed starts. */
private class Scope(val manifest: PluginManifest, val generation: Long) : PluginContext {
    override val id = manifest.id
    private val ownerThread = Thread.currentThread()
    private var accepting = true
    val bindings = mutableMapOf<String, Binding>()
    val cleanup = mutableListOf<() -> Unit>()
    private fun checkOpen() = check(Thread.currentThread() === ownerThread && accepting) { "Closed registration scope" }
    override fun register(key: String, binding: Binding) {
        checkOpen()
        require(manifest.contributions.any { it.key == key }) { "Undeclared capability: $key" }
        check(key !in bindings) { "Duplicate capability: $key" }
        bindings[key] = binding
    }
    override fun onDispose(cleanup: () -> Unit) {
        checkOpen()
        this.cleanup.add(cleanup)
    }
    fun seal() { accepting = false }
}

private class Session(val instance: Plugin, val scope: Scope) {
    fun close(): List<Throwable> {
        scope.seal()
        scope.bindings.clear()
        val errors = mutableListOf<Throwable>()
        fun attempt(action: () -> Unit) {
            try { action() } catch (t: Throwable) {
                if (t is VirtualMachineError || t is ThreadDeath) throw t
                errors.add(t)
            }
        }
        attempt { instance.stop() }
        scope.cleanup.asReversed().forEach { attempt(it) }
        scope.cleanup.clear()
        return errors
    }
}

private class Record(val spec: PluginManifest, val factory: () -> Plugin) {
    var session: Session? = null
    var failed = false
    val state get() = when {
        session != null -> PluginState.ACTIVE
        failed -> PluginState.FAILED
        else -> PluginState.DISABLED
    }
}

/** Single writer, atomic snapshots. Reject overlapping or reentrant writes rather than deadlocking callbacks. */
class PluginRegistry {
    private val busy = AtomicBoolean()
    private val records = linkedMapOf<String, Record>()
    private val active = linkedSetOf<String>()
    private var sequence = 0L
    private data class Published(val catalog: Catalog, val bindings: Map<Registration, Binding>)
    @Volatile private var published = Published(Catalog(emptyList(), emptyList()), emptyMap())

    fun catalog(): Catalog {
        val current = published.catalog
        return Catalog(current.plugins.map { it.copy(manifest = it.manifest.detached()) },current.entries.toList())
    }

    // Internal lookup only. A previous enable cycle's handle can never select a replacement binding.
    internal fun resolve(entry: Registration): Binding? = published.bindings[entry]
    fun owns(entry: Registration, binding: Binding): Boolean = published.bindings[entry] === binding

    private fun publish() {
        val bindings = mutableMapOf<Registration, Binding>()
        for (id in active) {
            val r = records.getValue(id)
            val s = checkNotNull(r.session).scope
            for (spec in r.spec.contributions) {
                bindings[Registration(id, spec, s.generation)] = s.bindings.getValue(spec.key)
            }
        }
        val order = compareByDescending<Registration> { it.spec.priority }.thenBy { it.id }
        published = Published(Catalog(records.values.map { PluginStatus(it.spec,it.state) },bindings.keys.sortedWith(order)), bindings)
    }

    private fun <T> write(block: () -> T): T {
        check(busy.compareAndSet(false,true)) { "Plugin lifecycle operation already running" }
        try { return block() } finally { busy.set(false) }
    }

    fun install(manifest: PluginManifest, factory: () -> Plugin) = write {
        val spec = manifest.detached().also { it.validate() }
        require(spec.id !in records) { "Duplicate plugin id: ${spec.id}" }
        records[spec.id] = Record(spec, factory)
        publish()
    }

    private fun plan(ids: Set<String>): List<String> {
        val pending = mutableSetOf<String>()
        val done = linkedSetOf<String>()
        fun visit(id: String) {
            if (id in active || id in done) return
            require(id in ids) { "Dependency not explicitly enabled: $id" }
            require(pending.size < 64 && pending.add(id)) { "Dependency cycle or excessive depth: $id" }
            val r = requireNotNull(records[id]) { "Unknown plugin: $id" }
            for ((dep,min) in r.spec.dependencies.toSortedMap()) {
                val target = requireNotNull(records[dep]) { "Missing dependency: $dep" }
                require(PluginManifest.meets(target.spec.version,min)) { "Incompatible dependency: $dep" }
                visit(dep)
            }
            pending.remove(id)
            done.add(id)
        }
        ids.sorted().forEach { visit(it) }
        return done.toList()
    }

    fun enable(id: String) = enableAll(setOf(id))

    /** Dependencies must be active or explicitly included. Nothing becomes visible until all starts succeed. */
    fun enableAll(ids: Set<String>) = write {
        val order = plan(ids.toSet())
        val staged = linkedMapOf<String, Session>()
        for (id in order) {
            val r = records.getValue(id)
            val scope = Scope(r.spec, ++sequence)
            try {
                val session = Session(r.factory(),scope)
                staged[id] = session
                session.instance.start(scope)
                scope.seal()
                check(scope.bindings.size == r.spec.contributions.size) { "Missing registrations: $id" }
            } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                r.failed = true
                val error = IllegalStateException("Activation failed: $id",failure)
                for ((key, session) in staged.entries.toList().asReversed()) {
                    val errors = session.close()
                    if (errors.isNotEmpty()) records.getValue(key).failed = true
                    errors.forEach { error.addSuppressed(it) }
                }
                publish()
                throw error
            }
        }
        for ((id,session) in staged) {
            val r = records.getValue(id)
            r.failed = false
            r.session = session
            active.add(id)
        }
        publish()
    }

    private fun stop(ids: Set<String>) {
        val victims = active.filter { it in ids }.asReversed().associateWith { id ->
            checkNotNull(records.getValue(id).session)
        }
        for (id in victims.keys) {
            records.getValue(id).session = null
            active.remove(id)
        }
        publish() // revoke before callbacks, including ones that fail
        val error = IllegalStateException("Plugin cleanup incomplete")
        for ((id,session) in victims) {
            val errors = session.close()
            if (errors.isNotEmpty()) records.getValue(id).failed = true
            errors.forEach { error.addSuppressed(it) }
        }
        if (error.suppressed.isNotEmpty()) {
            publish()
            throw error
        }
    }

    private fun stopTree(id: String) {
        require(id in records) { "Unknown plugin: $id" }
        val affected = mutableSetOf(id)
        // Active order is topological by construction.
        for (key in active) {
            if (records.getValue(key).spec.dependencies.keys.any { it in affected }) affected.add(key)
        }
        stop(affected)
    }
    fun disable(id: String) = write { stopTree(id) }
    fun disableAll() = write { stop(active.toSet()) }
    fun uninstall(id: String) = write {
        stopTree(id)
        records.remove(id)
        publish()
    }
}
