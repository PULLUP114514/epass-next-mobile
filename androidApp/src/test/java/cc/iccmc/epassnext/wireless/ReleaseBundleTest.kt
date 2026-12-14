package cc.iccmc.epassnext.wireless

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReleaseBundleTest {
    private val device = JSONObject("""{"schema":3,"abi":1,"firmware":{"model":"ArkEPassNext R0.5","platform":"srgncity","arch":"riscv64","rootfs":"other"},
        "items":[{"selected":true,"package":"epass-drm-app","version":"1-r0"}]}""")

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun writeZip(target: File, damaged: String? = null, manifestPlatform: String = "srgncity",
                         componentAbi: Int = 1) {
        val packages = """{"schema":3,"platform":"srgncity","arch":"riscv64","abi":1,"platform_package":{},"items":[
            {"id":"drm_app","package":"epass-drm-app","name":"主界面","version":"2-r0",
             "compatibility":{"platforms":["srgncity"],"arch":["riscv64"],"abi":[$componentAbi]}}]}""".encodeToByteArray()
        val bmc = ByteArray(512).apply { this[0] = 0xe9.toByte() }
        val fit = ByteArray(512).apply { byteArrayOf(0xd0.toByte(),0x0d,0xfe.toByte(),0xed.toByte()).copyInto(this) }
        val release = """{"board":"epass-next","platform":"$manifestPlatform","packages":{"abi":1,"rootfs_id":"123","sha256":"${sha(packages)}"},
            "artifacts":{"esp/epass_bmc.bin":{"bytes":512,"sha256":"${sha(bmc)}","ota_target":"bmc"},
            "boot.itb":{"bytes":512,"sha256":"${sha(fit)}","ota_target":"boot"},
            "u-boot.itb":{"bytes":512,"sha256":"${sha(fit)}"}}}""".encodeToByteArray()
        ZipOutputStream(FileOutputStream(target)).use { out ->
            fun entry(name: String, data: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(if (name == damaged) ByteArray(data.size) else data)
                out.closeEntry()
            }
            entry("release-manifest.json",release)
            entry("packages/packages.json",packages)
            entry("boot.itb",fit)
            entry("u-boot.itb",fit)
            entry("esp/epass_bmc.bin",bmc)
        }
    }

    @Test fun readOnlyVersionComparisonDoesNotNeedPackagePayloads() {
        val zip = File.createTempFile("epass-bundle", ".zip")
        try {
            writeZip(zip)
            val component = ReleaseBundle(zip, device).components.single()
            assertEquals("1-r0", component.current)
            assertEquals("2-r0", component.version)
            assertEquals("1-r0 → 2-r0", component.comparison)
            for (name in listOf("release-manifest.json", "packages/packages.json")) {
                writeZip(zip, name)
                assertTrue(name, runCatching { ReleaseBundle(zip, device) }.isFailure)
            }
        } finally { zip.delete() }
    }

    @Test fun checkFirmwareAndLoaderBeforeUploading() {
        val zip = File.createTempFile("firmware", ".zip")
        try {
            val otherAbi = JSONObject(device.toString()).put("abi",2)
            fun release() = ReleaseBundle(zip, otherAbi)
            writeZip(zip)
            assertEquals("2-r0", release().components.single().version)
            assertNull(release().firmware(OtaTarget.BMC).second)
            assertEquals(OtaTarget.LOADER,release().firmware(OtaTarget.BOOT).second?.target)
            assertTrue(runCatching { release().firmware(OtaTarget.LOADER) }.isFailure)
            val otherModel = JSONObject(device.toString())
            otherModel.getJSONObject("firmware").put("model", "ArkEPassNext R0.6")
            assertEquals(OtaTarget.BOOT, ReleaseBundle(zip, otherModel).firmware(OtaTarget.BOOT).first.target)
            for ((key, value) in mapOf("platform" to "testcity", "arch" to "armhf")) {
                val wrong = JSONObject(device.toString())
                wrong.getJSONObject("firmware").put(key, value)
                assertTrue(runCatching { ReleaseBundle(zip,wrong) }.isFailure)
            }
            writeZip(zip, manifestPlatform = "testcity")
            assertTrue(runCatching { release() }.isFailure)
            writeZip(zip, componentAbi = 2)
            assertTrue(runCatching { release() }.isFailure)
            for (name in listOf("esp/epass_bmc.bin","boot.itb","u-boot.itb")) {
                writeZip(zip, name)
                val target = if (name.endsWith(".bin")) OtaTarget.BMC else OtaTarget.BOOT
                assertTrue(name,runCatching { release().firmware(target) }.isFailure)
            }
        } finally { zip.delete() }
    }

    @Test fun readBuildrootReleaseIfProvided() {
        val path = System.getenv("EPASS_TEST_RELEASE")
        assumeTrue(!path.isNullOrEmpty())
        val zip = File(requireNotNull(path))
        val release = ReleaseBundle(zip,device)
        val setup = release.components.single { it.id == "quick_start" }
        assertEquals("快速上手", setup.title)
        assertEquals("2", setup.displayVersion)
        assertTrue(setup.description.isNotEmpty())
        assertEquals("主界面", release.components.single { it.id=="drm_app" }.title)
        assertEquals(setOf("drm_app","usb","files","display","fonts","quick_start","wifi_display"),
            release.components.map { it.id }.toSet())
        ZipFile(zip).use { archive ->
            assertFalse(archive.entries().asSequence().any { it.name.endsWith(".eppk", true) })
        }
        for (target in OtaTarget.entries.filter { it != OtaTarget.LOADER }) {
            val (image, loader) = release.firmware(target)
            assertEquals(target, image.target)
            assertEquals(target != OtaTarget.BMC, loader != null)
        }
    }
}
