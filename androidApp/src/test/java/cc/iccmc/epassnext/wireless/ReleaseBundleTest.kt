package cc.iccmc.epassnext.wireless

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.net.URI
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
                         componentAbi: Int = 1, omitted: String? = null,
                         defaults: List<String>? = null): RepoVersion {
        val packages = """{"schema":3,"platform":"srgncity","arch":"riscv64","abi":1,"platform_package":{},"items":[
            {"id":"drm_app","package":"epass-drm-app","name":"主界面","version":"2-r0",
             "compatibility":{"platforms":["srgncity"],"arch":["riscv64"],"abi":[$componentAbi]}}]}""".encodeToByteArray()
        val images = mapOf(
            "bmc" to ("esp/epass_bmc.bin" to ByteArray(512).apply { this[0] = 0xe9.toByte() }),
            "boot" to ("boot.itb" to testBootFit()),
            "rootfs" to ("rootfs.ubi" to "UBI#".encodeToByteArray().copyOf(131072)),
        ).filterKeys { it != omitted }
        val hashes = images.mapValues { sha(it.value.second) }
        val artifacts = JSONObject()
        for ((key, image) in images) {
            artifacts.put(image.first, JSONObject().put("bytes", image.second.size)
                .put("sha256", hashes.getValue(key)).put("ota_target", key))
        }
        val release = JSONObject("""{"board":"epass-next","platform":"$manifestPlatform",
            "packages":{"abi":1,"rootfs_id":"123","sha256":"${sha(packages)}"}}""").put("artifacts", artifacts)
        if (defaults != null) release.put("default_ota_targets", org.json.JSONArray(defaults))
        ZipOutputStream(FileOutputStream(target)).use { out ->
            fun entry(name: String, data: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(if (name == damaged) ByteArray(data.size) else data)
                out.closeEntry()
            }
            entry("release-manifest.json",release.toString().encodeToByteArray())
            entry("packages/packages.json",packages)
            for ((name, bytes) in images.values) entry(name, bytes)
        }
        return RepoVersion("系统", "", "1", PackageCompatibility(setOf("srgncity"), "riscv64", emptySet()),
            RepoArtifact(URI("https://example.org/fw.zip"), target.length(), target.readBytes().sha256()),
            null, false, hashes.keys, "123", targetHashes = hashes)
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
            val images = release().allFirmware()
            assertEquals(setOf(OtaTarget.BMC, OtaTarget.BOOT, OtaTarget.ROOTFS), images.map { it.target }.toSet())
            val otherModel = JSONObject(device.toString())
            otherModel.getJSONObject("firmware").put("model", "ArkEPassNext R0.6")
            assertEquals(OtaTarget.BOOT, ReleaseBundle(zip, otherModel).firmware(OtaTarget.BOOT).target)
            for ((key, value) in mapOf("platform" to "testcity", "arch" to "armhf")) {
                val wrong = JSONObject(device.toString())
                wrong.getJSONObject("firmware").put(key, value)
                assertTrue(runCatching { ReleaseBundle(zip,wrong) }.isFailure)
            }
            writeZip(zip, manifestPlatform = "testcity")
            assertTrue(runCatching { release() }.isFailure)
            writeZip(zip, componentAbi = 2)
            assertTrue(runCatching { release() }.isFailure)
            for ((name, target) in mapOf("esp/epass_bmc.bin" to OtaTarget.BMC, "boot.itb" to OtaTarget.BOOT,
                "rootfs.ubi" to OtaTarget.ROOTFS)) {
                writeZip(zip, name)
                assertTrue(runCatching { release().allFirmware() }.isFailure)
                assertTrue(name,runCatching { release().firmware(target) }.isFailure)
            }
        } finally { zip.delete() }
    }

    @Test fun localAndMatchingRemoteCannotOmitSystemOrDeclaredDefaultTargets() {
        val zip = File.createTempFile("partial-release", ".zip")
        try {
            for (missing in listOf("rootfs", "boot", "bmc")) {
                val defaults = listOf("boot", "rootfs", missing).distinct()
                val remote = writeZip(zip, omitted = missing, defaults = defaults)
                val bundle = ReleaseBundle(zip, device)
                for (source in listOf(null, remote)) {
                    val failure = assertThrows(IllegalArgumentException::class.java) { bundle.allFirmware(source) }
                    assertTrue(failure.message.orEmpty().contains(missing))
                }
            }
            writeZip(zip, omitted = "rootfs")
            val partial = ReleaseBundle(zip, device)
            assertThrows(IllegalArgumentException::class.java) { partial.allFirmware() }
            assertEquals(OtaTarget.BOOT, partial.firmware(OtaTarget.BOOT).target)
            val remote = writeZip(zip, omitted = "bmc", defaults = listOf("boot", "rootfs"))
            assertEquals(listOf(OtaTarget.BOOT, OtaTarget.ROOTFS),
                ReleaseBundle(zip, device).allFirmware(remote).map { it.target })
        } finally { zip.delete() }
    }

    @Test fun readBuildrootReleaseIfProvided() {
        val path = System.getenv("EPASS_TEST_RELEASE")
        assumeTrue(!path.isNullOrEmpty())
        val zip = File(requireNotNull(path))
        val release = ReleaseBundle(zip,device)
        assertEquals(4, release.allFirmware().size)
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
        for (target in OtaTarget.entries) {
            val image = release.firmware(target)
            assertEquals(target, image.target)
        }
    }
}
