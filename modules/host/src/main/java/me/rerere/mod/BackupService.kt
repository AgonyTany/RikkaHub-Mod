package me.rerere.mod

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Job and password stay in memory; only a single-use request ID crosses the intent boundary. */
object BackupJobs {
    internal class JobSpec(val key:CharArray?,val block:suspend (CharArray?,(String)->Unit)->Unit) {
        val id=UUID.randomUUID().toString()
        val done=CompletableDeferred<Unit>()
        var claimed=false
        private var job:Job?=null
        private var cancelRequested=false
        @Synchronized fun attachTask(task:Job) {
            check(job==null)
            job=task
            if(cancelRequested) task.cancel()
        }
        @Synchronized fun cancelClaimed() {
            cancelRequested=true
            job?.cancel()
        }
    }
    private var current:JobSpec?=null
    private val status=MutableStateFlow<String?>(null)
    val progress=status.asStateFlow()
    @Synchronized fun start(context:Context,password:CharArray?,body:suspend (CharArray?,(String)->Unit)->Unit):Deferred<Unit> {
        check(current==null)
        val spec=JobSpec(password?.copyOf(),body)
        current=spec;status.value="0 MiB"
        try {
            context.applicationContext.startForegroundService(Intent(context,BackupService::class.java).putExtra("job",spec.id))
            Handler(Looper.getMainLooper()).postDelayed({ expire(spec.id) },15000L)
        } catch(t:Exception) {finish(spec,t);throw t}
        return spec.done
    }
    @Synchronized private fun expire(id:String) {
        val spec=current ?: return
        if(spec.id==id && !spec.claimed) finish(spec,IllegalStateException("Backup service unavailable"))
    }
    @Synchronized internal fun claim(id:String?):JobSpec? = current?.takeIf { it.id==id && !it.claimed }?.also { it.claimed=true }
    @Synchronized internal fun report(spec:JobSpec,value:String) { if(current===spec) status.value=value }
    @Synchronized fun cancel(id:String?=null) {
        val spec=current ?: return
        if(id!=null && spec.id!=id) return
        if(!spec.claimed) finish(spec,CancellationException()) else spec.cancelClaimed()
    }
    @Synchronized internal fun finish(spec:JobSpec,cause:Throwable?) {
        spec.key?.fill('\u0000')
        if(current!==spec)return
        current=null;status.value=null
        if(cause==null) spec.done.complete(Unit) else spec.done.completeExceptionally(cause)
    }
}

class BackupService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val main=Handler(Looper.getMainLooper())
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val channel="mod_backup"
    private val number=38741
    private var active:String?=null
    override fun onBind(intent:Intent?)=null
    private fun notice(text:String,id:String?):Notification {
        val builder=Notification.Builder(this,channel).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(getString(R.string.mod_backup_job)).setContentText(text).setOnlyAlertOnce(true)
            .setOngoing(id!=null).setAutoCancel(id==null)
        if(id!=null) {
            val action=Intent(this,BackupService::class.java).setAction("stop").putExtra("job",id)
            val cancel=PendingIntent.getService(this,id.hashCode(),action,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,getString(R.string.mod_cancel),cancel).build())
        }
        return builder.build()
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val id=intent?.getStringExtra("job")
        if(intent?.action=="stop") { if(id!=null) BackupJobs.cancel(id);if(active==null) stopSelf();return START_NOT_STICKY }
        val spec=BackupJobs.claim(id)
        if(spec==null) {if(active==null) stopSelf();return START_NOT_STICKY}
        active=spec.id
        try {
            notifications.createNotificationChannel(NotificationChannel(channel,getString(R.string.mod_backup_job),NotificationManager.IMPORTANCE_LOW))
            startForeground(number,notice("0 MiB",spec.id))
        } catch(e:Exception) { active=null;BackupJobs.finish(spec,e);stopSelf();return START_NOT_STICKY }
        val task=scope.async(start=CoroutineStart.LAZY) {
            var last=0L
            spec.block(spec.key) { text ->
                ensureActive()
                val now=SystemClock.elapsedRealtime()
                if(now-last>=600L) {
                    last=now;BackupJobs.report(spec,text)
                    runCatching { notifications.notify(number,notice(text,spec.id)) }
                }
            }
        }
        spec.attachTask(task)
        task.invokeOnCompletion { cause -> main.post {
            if(active==spec.id) {
                active=null;stopForeground(STOP_FOREGROUND_REMOVE)
                val label=when(cause) { null->R.string.mod_backup_done;is CancellationException->R.string.mod_backup_cancelled;else->R.string.mod_backup_failure }
                runCatching {notifications.notify(number+1,notice(getString(label),null))}
                stopSelf()
            }
            BackupJobs.finish(spec,cause)
        } }
        task.start();return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int) { scope.cancel();stopSelf() }
    override fun onDestroy() { scope.cancel();super.onDestroy() }
}
