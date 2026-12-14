package cc.iccmc.epassnext.wireless

import cc.iccmc.epass.cast.CastLauncher
import kotlinx.coroutines.*

internal class CastSession : CastLauncher.ManagedSession {
    private val firstFrame = CompletableDeferred<Unit>()
    private val ended = CompletableDeferred<Unit>()

    override fun onFirstFrame() { firstFrame.complete(Unit) }
    override fun onEnd() { ended.complete(Unit) }

    suspend fun awaitEnd(useInput: Boolean, input: suspend () -> Unit) = coroutineScope {
        if (!useInput) return@coroutineScope ended.await()
        val controller = launch {
            firstFrame.await()
            if (!ended.isCompleted) input()
        }
        try { ended.await() } finally { controller.cancel() }
    }
}

internal fun castAddress(id: String): String {
    require(id.matches(Regex("[0-9a-fA-F]{12}"))) { "设备蓝牙标识无效" }
    return id.uppercase().chunked(2).joinToString(":")
}

internal suspend fun runCastInput(
    command: suspend (String) -> String,
    pair: suspend () -> Unit,
    lost: Deferred<Unit>,
    message: (String) -> Unit,
) {
    check(command("display-hid on") == "pair") { "设备未确认投屏键鼠" }
    message("请确认系统蓝牙键鼠配对")
    pair()
    message("正在连接蓝牙键鼠…")
    var attempts = 0
    while (!command("display-hid status").contains("secure=1 mouse=1 keyboard=1 enabled=1")) {
        check(attempts++ < 20) { "请在系统蓝牙设置中启用输入设备" }
        delay(400)
    }
    message("")
    while (true) {
        if (withTimeoutOrNull(5000) { lost.await() } != null) return
        command("display-hid status")
    }
}
