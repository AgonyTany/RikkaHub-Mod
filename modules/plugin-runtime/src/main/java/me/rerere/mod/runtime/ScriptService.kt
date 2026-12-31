package me.rerere.mod.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val EXECUTE = 1
private const val ABORT = 2
private const val PING = 3

/** One fresh VM per call. No host callback, account, network or file bindings. */
class ScriptService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private var running: Job? = null
    private var current = 0L
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val data = msg.data
        val token = data.getLong("token")
        val client = msg.replyTo
        if (msg.what == ABORT && current == token) running?.cancel()
        if (client != null && msg.what == PING) reply(client,
            if(running?.isCompleted==false) failure(Fault.BUSY) else Outcome.Success(Process.myUid().toString()))
        if (client != null && msg.what == EXECUTE) {
            if (Process.myUid() == applicationInfo.uid) reply(client, failure(Fault.WORKER))
            else if (running?.isCompleted == false) reply(client, failure(Fault.BUSY))
            else {
                current = token
                val timeout = data.getLong("timeout").coerceIn(1L,MAX_TIME)
                val guard = Runnable { if (current == token && running?.isCompleted == false) Process.killProcess(Process.myPid()) }
                main.postDelayed(guard, timeout + 1200)
                var result:Outcome=failure(Fault.WORKER)
                val job=scope.launch(start=CoroutineStart.LAZY) {
                    result=QuickEngine.run(data.getString("source").orEmpty(),data.getString("input").orEmpty(),timeout)
                }
                running=job
                // Reply on actual termination, including cancellation. An early ABORT request is
                // not a completion acknowledgement and does not release the worker slot.
                job.invokeOnCompletion { cause ->
                    main.removeCallbacks(guard)
                    reply(client,when(cause) {
                        null -> result
                        is CancellationException -> failure(Fault.INACTIVE)
                        else -> failure(Fault.WORKER)
                    })
                }
                job.start()
            }
        }
        true
    })
    private fun reply(client: Messenger, result: Outcome) {
        val message = Message.obtain().apply {
            data = Bundle().apply {
                when (result) {
                    is Outcome.Success -> putString("json",result.json)
                    is Outcome.Failure -> putString("fault",result.reason.name)
                }
            }
        }
        try { client.send(message) } catch (_: android.os.RemoteException) { /* caller has gone away */ }
    }
    override fun onBind(intent: Intent): IBinder = inbox.binder
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

internal class IsolatedEngine(context: Context) : Engine {
    private val app = context.applicationContext
    private companion object { val counter = AtomicLong() }
    private val needsIdleConfirmation=AtomicBoolean()
    internal suspend fun workerStatus() = exchange(PING,"","",MAX_TIME)
    internal suspend fun workerUid() = (workerStatus() as Outcome.Success).json.toInt()
    override suspend fun run(source: String,input: String,timeout: Long): Outcome {
        if (source.length > MAX_SOURCE || input.length > MAX_INPUT || timeout !in 1..MAX_TIME) return failure(Fault.TOO_LARGE)
        // If a transport lost the completion receipt, do not start another script until the
        // worker confirms it is idle (or a newly bound worker confirms the same).
        if(needsIdleConfirmation.get()) {
            if(workerStatus() !is Outcome.Success) return failure(Fault.BUSY)
            needsIdleConfirmation.set(false)
        }
        return exchange(EXECUTE,source,input,timeout)
    }
    private suspend fun exchange(kind: Int,source: String,input: String,timeout: Long): Outcome {
        val answer = CompletableDeferred<Outcome>()
        val token = counter.incrementAndGet()
        val closed = AtomicBoolean()
        val dispatchLock=Any()
        val response = Messenger(Handler(Looper.getMainLooper()) { msg ->
            val json = msg.data.getString("json")
            val fault = Fault.entries.firstOrNull { it.name == msg.data.getString("fault") }
            answer.complete(if (json != null && json.length <= MAX_OUTPUT) Outcome.Success(json) else failure(fault ?: Fault.WORKER))
            true
        })
        val connection = object : ServiceConnection {
            var remote: Messenger? = null
            var sent=false
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                synchronized(dispatchLock) {
                    if (closed.get() || answer.isCompleted) return
                    val target = Messenger(binder)
                    remote = target
                    try {
                        target.send(Message.obtain(null,kind).apply {
                            replyTo = response
                            data = Bundle().apply {
                                putLong("token",token);putLong("timeout",timeout)
                                putString("source",source);putString("input",input)
                            }
                        })
                        sent=true
                    } catch (_: Exception) { lost() }
                }
            }
            private fun lost() {
                if(kind==EXECUTE) needsIdleConfirmation.set(true)
                answer.complete(failure(Fault.WORKER))
            }
            override fun onServiceDisconnected(name: ComponentName) = lost()
            override fun onNullBinding(name: ComponentName) = lost()
            override fun onBindingDied(name: ComponentName) = lost()
        }
        return try {
            if (!app.bindService(Intent(app,ScriptService::class.java),connection,Context.BIND_AUTO_CREATE)) failure(Fault.WORKER)
            else withTimeoutOrNull(timeout + 5000L) { answer.await() } ?: failure(Fault.TIMEOUT)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failure(Fault.WORKER) }
        finally {
            val draining=synchronized(dispatchLock) {
                closed.set(true)
                if(kind==EXECUTE && connection.sent && !answer.isCompleted) connection.remote else null
            }
            try {
                if(draining!=null) withContext(NonCancellable) {
                    needsIdleConfirmation.set(true)
                    try { draining.send(Message.obtain(null,ABORT).apply { data=Bundle().apply { putLong("token",token) } }) }
                    catch (_: Exception) { /* require idle confirmation on the next invocation */ }
                    // Keep the service bound while waiting for completion or disconnection.
                    // The isolated-worker guard terminates an execution that cannot unwind.
                    val completed=withTimeoutOrNull(timeout+2500L) { answer.await() }
                    if(completed!=null && completed!=failure(Fault.WORKER)) needsIdleConfirmation.set(false)
                }
            } finally {
                answer.cancel()
                try { app.unbindService(connection) } catch (_: IllegalArgumentException) { /* not bound */ }
            }
        }
    }
}
