package cc.iccmc.epassnext.wireless

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import cc.iccmc.epassnext.manager.MainActivity
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicLong

internal enum class CapturePhase { Preparing, Recording, Finishing }

internal object BootCapture {
    private data class Request(val ble: NextBle, val id: String, val finish: CompletableDeferred<Unit>)
    private var request: Request? = null
    var phase by mutableStateOf<CapturePhase?>(null)
        private set
    val active get() = phase != null
    var bmcBytes by mutableLongStateOf(0)
        private set
    var uartBytes by mutableLongStateOf(0)
        private set
    var result by mutableStateOf("")
        private set
    var file by mutableStateOf<File?>(null)
        private set
    var shareError by mutableStateOf("")
    var shareRequest by mutableStateOf<File?>(null)
        private set

    fun start(context: Context, ble: NextBle, id: String) {
        if (active) return
        result = ""
        shareError = ""
        shareRequest = null
        file = null
        bmcBytes = 0
        uartBytes = 0
        request = Request(ble, id, CompletableDeferred())
        phase = CapturePhase.Preparing
        try {
            ContextCompat.startForegroundService(context, Intent(context, BootCaptureService::class.java))
        } catch (e: Exception) {
            failToStart(e)
        }
    }

    fun finish() {
        if (phase != CapturePhase.Recording) return
        phase = CapturePhase.Finishing
        request?.finish?.complete(Unit)
    }

    fun shareHandled() { shareRequest = null }

    fun failToStart(error: Exception) {
        result = "无法开始采集：${error.localizedMessage ?: "启动服务失败"}"
        request = null
        phase = null
    }

    suspend fun record(context: Context) = coroutineScope {
        val session = request ?: return@coroutineScope
        val bmc = AtomicLong()
        val uart = AtomicLong()
        var output: BootDiagnosticFile? = null
        var problem: String? = null
        val counter = launch {
            while (true) {
                bmcBytes = bmc.get()
                uartBytes = uart.get()
                delay(350)
            }
        }
        try {
            val log = createCaptureOutput({ BootDiagnosticFile.create(context, session.id) }) { output = it }
            currentCoroutineContext().ensureActive()
            session.ble.captureBoot(
                onChunk = { isBmc, bytes ->
                    log.append(isBmc, bytes)
                    (if (isBmc) bmc else uart).addAndGet(bytes.size.toLong())
                },
                onArmed = {
                    log.markResetRequested()
                    phase = CapturePhase.Recording
                },
                finish = session.finish,
            )
        } catch (e: Exception) {
            problem = e.localizedMessage ?: "采集连接中断"
        } finally {
            counter.cancel()
            bmcBytes = bmc.get()
            uartBytes = uart.get()
            val reason = problem?.let { "采集中断或不完整：$it" } ?: "用户完成采集"
            withContext(NonCancellable) {
                try {
                    output?.let { log ->
                        withContext(Dispatchers.IO) { log.finish(reason) }
                        file = log.file
                        if (session.finish.isCompleted) shareRequest = log.file
                    }
                    result = if (problem == null) "采集已完成" else reason
                } catch (e: Exception) {
                    result = "诊断文件保存失败：${e.localizedMessage ?: "写入失败"}"
                } finally {
                    request = null
                    phase = null
                }
            }
        }
    }
}

// Register ownership on the creating dispatcher. Cancellation can discard a
// withContext result before the caller has a chance to store it for finally.
internal suspend fun <T> createCaptureOutput(create: () -> T, own: (T) -> Unit): T =
    withContext(Dispatchers.IO) { create().also(own) }

class BootCaptureService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) return START_NOT_STICKY
        try {
            val channel = "boot_diagnostics"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "启动诊断采集", NotificationManager.IMPORTANCE_LOW)
            )
            val open = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setAction(OPEN_BOOT_CAPTURE)
            val notification = Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("正在采集 ePass 启动日志")
                .setContentText("点击返回，可完成采集并分享 TXT")
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .build()
            startForeground(37, notification)
            job = scope.launch {
                try { BootCapture.record(applicationContext) }
                finally { stopSelf() }
            }
        } catch (e: Exception) {
            BootCapture.failToStart(e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val OPEN_BOOT_CAPTURE = "cc.iccmc.epassnext.manager.OPEN_BOOT_CAPTURE"
    }
}
