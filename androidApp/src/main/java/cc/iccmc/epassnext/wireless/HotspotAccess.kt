package cc.iccmc.epassnext.wireless

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import android.system.ErrnoException
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketException
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

internal fun requireHotspotOwner(current: Boolean, closing: Boolean) {
    if (!current || closing) throw CancellationException("管理器页面已关闭，请重新连接热点")
}

internal class HotspotAccess(private val activity: ComponentActivity) {
    private var permission: CompletableDeferred<Boolean>? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private val askPermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission?.complete(it)
    }
    private val addNetwork = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val codes = it.data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)
        approval?.complete(it.resultCode == Activity.RESULT_OK && codes?.singleOrNull() in
            listOf(Settings.ADD_WIFI_RESULT_SUCCESS, Settings.ADD_WIFI_RESULT_ALREADY_EXISTS))
    }

    private fun checkOwner() = requireHotspotOwner(current === this, activity.isFinishing || activity.isDestroyed)

    suspend fun requestPermission() {
        checkOwner()
        val name = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (activity.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED) return
        val answer = CompletableDeferred<Boolean>()
        permission = answer
        try {
            askPermission.launch(name)
            check(answer.await()) { "需要附近设备权限才能连接通行证热点" }
        } finally { permission = null }
    }

    suspend fun joinSystem(ssid: String, password: String) {
        checkOwner()
        check(Build.VERSION.SDK_INT >= 30)
        val suggestion = WifiNetworkSuggestion.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(
            Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion))
        val answer = CompletableDeferred<Boolean>()
        approval = answer
        try {
            addNetwork.launch(intent)
            check(answer.await()) { "系统未允许连接设备热点" }
        } finally { approval = null }
    }

    fun close() {
        permission?.cancel()
        approval?.cancel()
        if (current === this) current = null
    }

    companion object { var current: HotspotAccess? = null }
}

internal fun provesHotspot(origin: String, token: String, network: Network? = null): Boolean {
    val nonce = UUID.randomUUID().toString().replace("-", "")
    val url = URL("$origin/v1/hotspot-proof")
    val connection = try {
        (network?.openConnection(url, Proxy.NO_PROXY) ?: url.openConnection(Proxy.NO_PROXY)) as HttpURLConnection
    } catch (_: IOException) { return false }
    return try {
        connection.connectTimeout = 800
        connection.readTimeout = 1200
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("X-Epass-Challenge", nonce)
        if (connection.responseCode != 200) return false
        val expected = MessageDigest.getInstance("SHA-256").digest((token + nonce).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        val actual = connection.inputStream.use { it.buffered().readNBytesCompat(65) }
        MessageDigest.isEqual(expected.encodeToByteArray(), actual)
    } catch (_: IOException) { false } finally { connection.disconnect() }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var offset = 0
    while (offset < limit) {
        val n = read(bytes, offset, limit - offset)
        if (n < 0) break
        offset += n
    }
    return bytes.copyOf(offset)
}

@Suppress("DEPRECATION")
private fun wifiNetworks(cm: ConnectivityManager): Set<Network> = cm.allNetworks.filterTo(mutableSetOf()) {
    val caps = cm.getNetworkCapabilities(it)
    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
}

private suspend fun provenLocalHotspot(
    cm: ConnectivityManager, ip: String, origin: String, token: String, checkPeer: () -> Unit,
): WifiRoute? {
    val peer = InetAddresses.parseNumericAddress(ip)
    fun onLink(props: LinkProperties?) = props?.routes?.any {
        !it.isDefaultRoute && !it.hasGateway() && it.matches(peer)
    } == true
    // Android 可保留蜂窝或 VPN 为默认路由，即使热点 DHCP 已经完成。
    for (wifi in wifiNetworks(cm)) {
        if (!onLink(cm.getLinkProperties(wifi))) continue
        checkPeer()
        val lost = CompletableDeferred<Unit>()
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { if (network == wifi) lost.complete(Unit) }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (network == wifi && blocked) lost.complete(Unit)
            }
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (network == wifi && !onLink(properties)) lost.complete(Unit)
            }
        }
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), observer)
        val route = WifiRoute(wifi, lost) { runCatching { cm.unregisterNetworkCallback(observer) } }
        var keep = false
        try {
            val ok = withContext(Dispatchers.IO) { provesHotspot(origin, token, wifi) }
            checkPeer()
            keep = ok && !lost.isCompleted && onLink(cm.getLinkProperties(wifi))
            if (keep) return route
        } finally { if (!keep) route.close() }
    }
    return null
}

private fun watchSystemHotspot(context: Context, cm: ConnectivityManager, originalWifi: Set<Network>): WifiRoute {
    val defaultRoute = systemRoute(context)
    val lost = CompletableDeferred<Unit>()
    val defaultLost = defaultRoute.lost.invokeOnCompletion { lost.complete(Unit) }
    // A VPN can remain the default Network while the physical Wi-Fi underneath it changes.
    val observer = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { if (network !in originalWifi) lost.complete(Unit) }
        override fun onLost(network: Network) { if (network in originalWifi) lost.complete(Unit) }
    }
    try {
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), observer)
    } catch (e: Exception) { defaultLost.dispose(); defaultRoute.close(); throw e }
    return WifiRoute(null, lost) {
        defaultLost.dispose()
        runCatching { cm.unregisterNetworkCallback(observer) }
        defaultRoute.close()
    }
}

internal fun socketBindingDenied(error: IOException): Boolean =
    generateSequence<Throwable>(error) { it.cause }.any {
        val message = it.message.orEmpty()
        it is ErrnoException && it.errno == OsConstants.EPERM ||
            message.contains("EPERM", ignoreCase = true) &&
                (it is SocketException || message.contains("bind", ignoreCase = true))
    }

internal suspend fun <T> probeHotspotRoutes(
    preferSystem: Boolean, systemSupported: Boolean, checkPeer: () -> Unit,
    boundProbe: suspend () -> T, provenSystemProbe: suspend () -> T,
): T {
    checkPeer()
    if (!preferSystem || !systemSupported) {
        try { return boundProbe() }
        catch (e: IOException) {
            if (!systemSupported || !socketBindingDenied(e)) throw e
        }
    }
    checkPeer()
    return provenSystemProbe()
}

internal suspend fun provenSystemRoute(context: Context, origin: String, token: String, checkPeer: () -> Unit): WifiRoute? {
    checkPeer()
    require(token.matches(Regex("[0-9a-fA-F]{32}"))) { "管理令牌应为 32 位十六进制" }
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val before = cm.activeNetwork ?: return null
    val wifi = wifiNetworks(cm)
    val route = watchSystemHotspot(context, cm, wifi)
    var keep = false
    try {
        val proven = withContext(Dispatchers.IO) { provesHotspot(origin, token) }
        checkPeer()
        keep = proven && cm.activeNetwork == before && wifiNetworks(cm) == wifi && !route.lost.isCompleted
        return if (keep) route else null
    } finally { if (!keep) route.close() }
}

internal class HotspotUnavailable(message: String) : IOException(message)

// Releasing WifiNetworkSpecifier is asynchronous. Give Android a chance to
// detach the old network before the same SSID returns with a fresh password.
internal suspend fun settlePreviousHotspot(ageMs: Long?, wait: suspend (Long) -> Unit = { delay(it) }): Boolean {
    if (ageMs == null || ageMs !in 0L..10_000L) return false
    if (ageMs < 2_500L) wait(2_500L - ageMs)
    return true
}

internal suspend fun <T> joinBoundHotspot(
    recentStop: Boolean, checkPeer: () -> Unit,
    settle: suspend () -> Unit = { delay(2_000) }, handshake: suspend () -> T,
): T {
    currentCoroutineContext().ensureActive()
    checkPeer()
    try {
        return handshake()
    } catch (e: IOException) {
        if (!recentStop || (e !is HotspotUnavailable && e !is ConnectException) || socketBindingDenied(e)) throw e
    }
    // The failed route and its callback have already been released. Reacquire
    // it once, while the same BLE peer owns this AP. Never replay a lease user.
    currentCoroutineContext().ensureActive()
    checkPeer()
    settle()
    currentCoroutineContext().ensureActive()
    checkPeer()
    return handshake()
}

internal suspend fun <T> joinDeviceHotspot(
    context: Context, ssid: String, password: String, ip: String, origin: String, token: String,
    checkPeer: () -> Unit, recentStop: Boolean = false, confirmManagement: suspend (WifiRoute) -> T,
): T {
    suspend fun prompt(block: suspend HotspotAccess.() -> Unit) = withContext(Dispatchers.Main.immediate) {
        checkPeer()
        requireNotNull(HotspotAccess.current) { "请返回管理器连接设备热点" }.block()
    }
    prompt { requestPermission() }
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val vpn = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    suspend fun proveCurrentRoute() = provenLocalHotspot(cm, ip, origin, token, checkPeer)
        ?: provenSystemRoute(context, origin, token, checkPeer)
    suspend fun confirm(route: WifiRoute): T = try {
        checkPeer()
        if (route.lost.isCompleted) throw HotspotUnavailable("热点验证期间网络已改变")
        confirmManagement(route)
    } catch (e: Throwable) { route.close(); throw e }
    if (vpn) proveCurrentRoute()?.let { return confirm(it) }
    // 无互联网的已保存网络会被 Android 停用，优先显式请求本次操作使用的本地 Wi-Fi。
    return probeHotspotRoutes(false, Build.VERSION.SDK_INT >= 30, checkPeer,
        boundProbe = {
            joinBoundHotspot(recentStop, checkPeer) {
                confirm(routeToDevice(context, "ap", ssid, password, ip))
            }
        },
        provenSystemProbe = {
            val route = proveCurrentRoute() ?: run {
                prompt { joinSystem(ssid, password) }
                withTimeoutOrNull(45000) {
                    var candidate = proveCurrentRoute()
                    while (candidate == null) { delay(450); candidate = proveCurrentRoute() }
                    candidate
                } ?: error("已获准加入热点，但系统网络未能到达这台通行证")
            }
            confirm(route)
        })
}
