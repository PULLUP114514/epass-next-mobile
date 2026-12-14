package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.coroutines.ContinuationInterceptor

internal const val PACKAGE_CATALOG = "/run/epass-packages/catalog.json"
internal suspend fun readBleCatalog(peer: JSONObject): JSONObject =
    withBleFiles(peer) { files ->
        JSONObject(files.readFile(PACKAGE_CATALOG, 1024 * 1024).decodeToString()).also {
            require(it.packageDevice().platform == peer.optString("platform")) { "设备与系统报告的平台不一致" }
        }
    }

internal suspend fun <T> withBleFiles(peer: JSONObject, action: (WirelessFiles) -> T): T =
    withContext(Dispatchers.IO) {
        val parent = currentCoroutineContext().minusKey(ContinuationInterceptor)
        fun checkPeer() {
            parent.ensureActive()
            check(NextWireless.identity === peer) { "蓝牙设备已改变" }
        }
        checkPeer()
        action(WirelessFiles { request ->
            checkPeer()
            runBlocking(parent) { NextWireless.readBleFileFrame(request) }.also { checkPeer() }
        })
    }
