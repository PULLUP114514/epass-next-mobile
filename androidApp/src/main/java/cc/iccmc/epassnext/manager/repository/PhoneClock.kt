package cc.iccmc.epassnext.manager.repository

import cc.iccmc.epassnext.clock.DeviceClock
import cc.iccmc.epassnext.clock.syncDeviceClock
import kotlinx.coroutines.CancellationException
import java.time.ZonedDateTime

internal suspend fun syncWirelessClock(force: Boolean, command: suspend (String) -> String): DeviceClock? {
    val now = ZonedDateTime.now()
    return syncDeviceClock(force, now.toEpochSecond(), now.offset.totalSeconds / 60, command)
}

internal suspend fun automaticClockMessage(sync: suspend () -> DeviceClock?): String = try {
    if (sync() == null) "设备已关闭自动校时，本次跳过" else "已按设备设置自动校时"
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    "自动校时失败：${e.message ?: "设备未确认"}"
}
