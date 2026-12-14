package cc.iccmc.epassnext.manager.repository

import org.junit.Assert.*
import org.junit.Test

class ManagerReleaseTest {
    private val app = "cc.iccmc.epassnext.manager"
    private val manifest = """{"applicationId":"$app","versionCode":2,"versionName":"0.1.1",
        "apkUrl":"https://epmanifest.iccmc.cc/android/ePass-Next-0.1.1.apk","bytes":5000000,
        "sha256":"${"a".repeat(64)}","certificateSha256":"${"b".repeat(64)}","changelog":"更新"}"""

    @Test fun updateUsesVersionCode() {
        val item = ManagerRelease.parse(manifest, app)
        assertTrue(item.newerThan(1))
        assertFalse(item.newerThan(2))
        assertFalse(item.newerThan(3))
    }

    @Test fun rejectsAnotherAppOrDownloadHost() {
        for (bad in listOf(manifest.replace(app, "cc.iccmc.epassmanager"),
            manifest.replace("epmanifest.iccmc.cc","example.com"),manifest.replace("0.1.1.apk","0.1.2.apk"))) {
            assertThrows(IllegalArgumentException::class.java) { ManagerRelease.parse(bad, app) }
        }
    }
}
