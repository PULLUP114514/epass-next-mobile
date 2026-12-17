package cc.iccmc.epassnext.manager.repository

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class UpdateHistory(
    val checkedAt: Long = 0,
    val latestCode: Long = 0,
    val skippedCode: Long = 0
)

internal class ManagerUpdates(
    private val scope: CoroutineScope,
    private val installed: Long,
    initial: UpdateHistory,
    private val save: (UpdateHistory) -> Unit,
    private val fetch: suspend () -> ManagerRelease,
    private val now: () -> Long = System::currentTimeMillis
) {
    private var history by mutableStateOf(initial)
    private var checking = false
    private var promptOnSuccess = false
    var release by mutableStateOf<ManagerRelease?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var visible by mutableStateOf(false)
        private set
    val badge get() = history.latestCode > installed && history.latestCode != history.skippedCode

    fun check(manual: Boolean = false) {
        if (manual) {
            visible = true
            promptOnSuccess = false
        } else if (visible) return
        if (checking) return
        val time = now()
        if (!manual && history.checkedAt > 0 && time - history.checkedAt in 0 until 86_400_000L) return
        checking = true
        promptOnSuccess = !manual
        release = null
        problem = null
        scope.launch {
            try {
                val latest = fetch()
                release = latest
                history = history.copy(checkedAt = time, latestCode = latest.code)
                save(history)
                if (promptOnSuccess && badge) visible = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!manual) {
                    history = history.copy(checkedAt = time)
                    save(history)
                }
                if (visible) problem = e.message ?: "无法检查更新，请稍后重试"
            } finally {
                checking = false
            }
        }
    }

    fun dismiss(skip: Boolean = false) {
        visible = false
        if (skip && release != null) {
            history = history.copy(skippedCode = requireNotNull(release).code)
            save(history)
        }
    }
}

internal class ManagerUpdateModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("manager_updates", Context.MODE_PRIVATE)
    val updates = ManagerUpdates(
        viewModelScope, app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode,
        UpdateHistory(prefs.getLong("checkedAt", 0), prefs.getLong("latest", 0), prefs.getLong("skipped", 0)),
        save = { history ->
            prefs.edit().putLong("checkedAt", history.checkedAt).putLong("latest", history.latestCode)
                .putLong("skipped", history.skippedCode).apply()
        },
        fetch = { ManagerRelease.fetch(app.packageName) }
    )
}
