package cc.iccmc.epassnext.manager.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal data class ManagerRelease(
    val code: Long, val version: String, val apkUrl: String, val bytes: Long,
    val sha256: String, val certificate: String, val changelog: String
) {
    fun newerThan(installed: Long) = code > installed

    companion object {
        private const val BASE = "https://epmanifest.iccmc.cc/android/"
        private val hash = Regex("[0-9a-f]{64}")

        fun parse(text: String, packageName: String): ManagerRelease {
            val json = JSONObject(text)
            require(json.getString("applicationId") == packageName) { "管理器包名不匹配" }
            val code = json.getLong("versionCode")
            val version = json.getString("versionName")
            val url = json.getString("apkUrl")
            val bytes = json.getLong("bytes")
            val digest = json.getString("sha256")
            val certificate = json.getString("certificateSha256")
            require(code > 0 && bytes > 0 && hash.matches(digest) && hash.matches(certificate) &&
                version.matches(Regex("[0-9]+(?:[.][0-9]+){2}")) &&
                url == "${BASE}ePass-Next-$version.apk") { "管理器更新清单无效" }
            return ManagerRelease(code, version, url, bytes, digest, certificate, json.getString("changelog"))
        }

        suspend fun fetch(packageName: String) = withContext(Dispatchers.IO) {
            val connection = URL(BASE + "manifest.json").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                check(connection.responseCode == 200) { "获取更新清单失败 HTTP ${connection.responseCode}" }
                connection.inputStream.bufferedReader().use { parse(it.readText(), packageName) }
            } finally {
                connection.disconnect()
            }
        }
    }
}
