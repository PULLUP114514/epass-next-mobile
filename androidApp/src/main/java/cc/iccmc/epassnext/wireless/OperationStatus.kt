package cc.iccmc.epassnext.wireless

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

internal class OperationStatus {
    var message by mutableStateOf("")
    var running by mutableStateOf(false)
        private set

    suspend fun run(label: String, action: suspend () -> String) {
        running = true
        message = label
        try {
            message = action()
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) {
                message = ""
                throw e
            }
            message = e.message ?: "设备操作失败"
        } finally {
            running = false
        }
    }
}
