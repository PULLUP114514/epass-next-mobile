package cc.iccmc.epassnext.clock

data class DeviceClock(val valid: Boolean, val automatic: Boolean, val offsetMinutes: Int, val revision: Long, val epoch: Long) {
    companion object {
        fun parse(reply: String): DeviceClock {
            val parts = reply.trim().split(Regex("\\s+")).map { it.toLongOrNull() }
            require(parts.size == 5 && parts.all { it != null }) { "设备时间状态格式错误" }
            val (valid, automatic, offset, revision, epoch) = parts.filterNotNull()
            require(valid in 0..1 && automatic in 0..1 && offset in -720..840 &&
                (if (valid == 1L) revision in 1..0xffffffffL && epoch in 1577786400L until 4102488000L
                 else revision == 0L && epoch == 0L)) { "设备时间状态无效" }
            return DeviceClock(valid == 1L, automatic == 1L, offset.toInt(), revision, epoch)
        }
    }
}

fun clockRequest(force: Boolean, epoch: Long, offsetMinutes: Int): String {
    require(epoch in 1577786400L until 4102488000L && offsetMinutes in -720..840) { "手机时间或时区超出设备范围" }
    return "${if (force) "date" else "time"} $epoch $offsetMinutes"
}

suspend fun syncDeviceClock(force: Boolean, epoch: Long, offsetMinutes: Int, command: suspend (String) -> String): DeviceClock? {
    val start = kotlin.time.TimeSource.Monotonic.markNow()
    val result = command(clockRequest(force, epoch, offsetMinutes)).trim()
    if (!force && result == "disabled") return null
    check(result == "applied") { "设备未确认校时：$result" }
    return DeviceClock.parse(command("time-status")).also {
        check(it.valid) { "校时后设备时间无效" }
        check(it.offsetMinutes == offsetMinutes) { "校时后设备时区与请求不符，请刷新核对" }
        // Device seconds can advance while the two BLE commands are in flight.
        val elapsed = start.elapsedNow().inWholeSeconds
        check(it.epoch - epoch in -1L..(elapsed + 2)) { "校时后设备时间与请求不符，请刷新核对" }
    }
}
