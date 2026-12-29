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
        if (client != null && msg.what == PING) reply(client, Outcome.Success(Process.myUid().toString()))
        if (client != null && msg.what == EXECUTE) {
            if (Process.myUid() == applicationInfo.uid) reply(client, failure(Fault.WORKER))
            else if (running?.isCompleted == false) reply(client, failure(Fault.BUSY))
            else {
                current = token
                val timeout = data.getLong("timeout").coerceIn(1L,MAX_TIME)
                val guard = Runnable { if (current == token && running?.isCompleted == false) Process.killProcess(Process.myPid()) }
                main.postDelayed(guard, timeout + 1200)
                running = scope.launch {
                    val result = QuickEngine.run(data.getString("source").orEmpty(),data.getString("input").orEmpty(),timeout)
                    reply(client,result)
                }.also { it.invokeOnCompletion { main.removeCallbacks(guard) } }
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
    internal suspend fun workerUid() = (exchange(PING,"","",MAX_TIME) as Outcome.Success).json.toInt()
    override suspend fun run(source: String,input: String,timeout: Long): Outcome {
        if (source.length > MAX_SOURCE || input.length > MAX_INPUT || timeout !in 1..MAX_TIME) return failure(Fault.TOO_LARGE)
        return exchange(EXECUTE,source,input,timeout)
    }
    private suspend fun exchange(kind: Int,source: String,input: String,timeout: Long): Outcome {
        val answer = CompletableDeferred<Outcome>()
        val token = counter.incrementAndGet()
        val closed = AtomicBoolean()
        val response = Messenger(Handler(Looper.getMainLooper()) { msg ->
            val json = msg.data.getString("json")
            val fault = Fault.entries.firstOrNull { it.name == msg.data.getString("fault") }
            answer.complete(if (json != null && json.length <= MAX_OUTPUT) Outcome.Success(json) else failure(fault ?: Fault.WORKER))
            true
        })
        val connection = object : ServiceConnection {
            @Volatile var remote: Messenger? = null
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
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
                } catch (_: Exception) { lost() }
            }
            private fun lost() { answer.complete(failure(Fault.WORKER)) }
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
            closed.set(true)
            if (!answer.isCompleted) {
                try { connection.remote?.send(Message.obtain(null,ABORT).apply { data=Bundle().apply { putLong("token",token) } }) }
                catch (_: Exception) { /* binder dead */ }
            }
            answer.cancel()
            try { app.unbindService(connection) } catch (_: IllegalArgumentException) { /* not bound */ }
        }
    }
}
