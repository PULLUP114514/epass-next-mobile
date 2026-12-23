package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MaterialPathsTest {
    private val validUuid = "a0000000-0000-4000-8000-000000000001"
    private val batch = operatorRequestId()
    @get:Rule val temporary = TemporaryFolder()
    private val loop = ""","loop":{"file":"loop.mp4"}"""
    private val config by lazy { temporary.newFile("epconfig.json").apply { writeText("""{"version":2$loop}""") } }

    private fun payload(uuid: String, vararg paths: String, size: Long = 1) =
        MaterialPayload(uuid, (listOf("epconfig.json", "loop.mp4") + paths).map {
            val source = if (it == "epconfig.json") config else File(temporary.root, it)
            val bytes = when (it) {
                "epconfig.json" -> source.length()
                in paths -> size
                else -> 1
            }
            MaterialPayloadFile(source, it, bytes, FileTime.fromMillis(0), null)
        })

    @Test fun preflightUsesReceiverLimitsForDirectoryDepthAndConfigBytes() {
        config.writeText(config.readText().padEnd(128 * 1024))
        payload(validUuid, "d/".repeat(32) + "clip").requireUploadable(batch)
        assertThrows(IllegalArgumentException::class.java) {
            payload(validUuid, "d/".repeat(33) + "clip").requireUploadable(batch)
        }
        assertThrows(IllegalArgumentException::class.java) {
            payload(validUuid.replace("-", "")).requireUploadable(batch)
        }
        config.appendText(" ")
        assertThrows(IllegalArgumentException::class.java) { payload(validUuid).requireUploadable(batch) }
    }

    @Test fun checksUuidAndAllPathSegmentsWithoutNormalizingNames() {
        payload(validUuid, "图标/Résumé.png", "图标/Re\u0301sume\u0301.png", "other/Résumé.png",
            "manifest.json", "free~1.txt", "中".repeat(85)).requireUploadable(batch)
        for (path in listOf("a?/x", "a./x", "a/x ", "a/b:c", "a/a\\b", "a/\u007f", "a//x", "a/../x",
            "a/" + "中".repeat(85) + "x")) {
            val error = assertThrows(IllegalArgumentException::class.java) { payload(validUuid, path).requireUploadable(batch) }
            assertTrue(error.message.orEmpty().contains(path))
        }
        assertThrows(IllegalArgumentException::class.java) { payload("bad:id").requireUploadable(batch) }
    }

    @Test fun conflictsArePerDirectoryAndCoverFilesFoldersAndGeneratedShortNamesInEitherOrder() {
        for ((first, second) in listOf(
            "icons/Résumé.txt" to "icons/résumé.txt",
            "icons/a.jpg" to "Icons/b.jpg",
            "icons/cover" to "icons/COVER/b.jpg",
            "icons/cover" to "icons/cover/b.jpg",
            "icons/longfilename.png" to "icons/LONGFI~1.PNG",
            "longfolder/a.jpg" to "LONGFO~1/b.jpg",
        )) {
            for ((a, b) in listOf(first to second, second to first)) {
                val error = assertThrows(IllegalArgumentException::class.java) {
                    payload(validUuid, a, b).requireUploadable(batch)
                }
                assertTrue(error.message.orEmpty().contains(b))
                assertTrue(error.message.orEmpty().contains(a.substringBefore('/')))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { payload(validUuid, "EPCONF~1.JSO").requireUploadable(batch) }
    }

    @Test fun longestStagedPathLeavesOneByteInSmallFramesAndSizeLimitIsPerFile() {
        val prefix = "/sd/assets/.epass-operators-$batch/data/"
        val folders = ("中".repeat(85) + "/").repeat(7)
        val path = folders + "x".repeat(1915 - (prefix + folders).encodeToByteArray().size)
        payload(validUuid, path, "video.mp4", size = 0xffff_ffffL).requireUploadable(batch)
        assertThrows(IllegalArgumentException::class.java) { payload(validUuid, path + "x").requireUploadable(batch) }
        assertThrows(IllegalArgumentException::class.java) { ZipImport.import(temporary.root, archive("unit", path + "x")) }
        ZipImport.import(temporary.root, archive("unit", path))
        val error = assertThrows(IllegalArgumentException::class.java) {
            payload(validUuid, "video.mp4", size = 0x1_0000_0000L).requireUploadable(batch)
        }
        assertTrue(error.message.orEmpty().contains("video.mp4"))
    }

    @Test fun preflightLeavesInvalidItemsPendingAndKeepsSuccessfulOnesOutOfRetries() = runBlocking {
        val results = BatchResults()
        results.items = listOf(validUuid, validUuid.uppercase(), "bad").map { BatchItem(it, it) }
        fun load(uuid: String) = if (uuid == "bad") payload(uuid, "icons/bad?.jpg") else payload(uuid)
        assertEquals(listOf(validUuid), results.preflight(batch, ::load).map { it.uuid })
        assertTrue(results.items[1].error?.reason.orEmpty().contains(validUuid))
        assertTrue(results.items[2].error?.reason.orEmpty().contains("icons/bad?.jpg"))
        assertEquals("预检素材", results.items[2].error?.operation)
        assertTrue(results.items[2].error?.path.orEmpty().contains("bad/icons/bad?.jpg"))
        results.published(validUuid)
        assertTrue(results.preflight(batch, ::load).isEmpty())
        assertEquals(listOf(validUuid.uppercase(), "bad"), results.pending.map { it.uuid })
    }

    @Test fun newUuidsCheckCatalogDirectoryNamesWhileReplacementsKeepTheirOldDirectory() {
        val results = BatchResults()
        results.items = listOf(BatchItem("unit", "unit"), BatchItem("existing", "existing"))
        val installed = RemoteMaterialInfo(MaterialInfo("unit", "unit", "", "", null), MaterialStorage.NAND, "Existing")
        val ready = results.checkTargets(listOf(payload("unit"), payload("existing")), listOf(installed))
        assertEquals(listOf("unit"), ready.map { it.uuid })
        assertTrue(results.items.last().error?.reason.orEmpty().contains("Existing"))
    }

    private fun archive(uuid: String, vararg paths: String, extra: String = loop, empty: Boolean = false) = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            zip.putNextEntry(ZipEntry("pack/epconfig.json"))
            zip.write("""{"version":2,"uuid":"$uuid"$extra}""".encodeToByteArray())
            zip.putNextEntry(ZipEntry("pack/loop.mp4"))
            zip.write(1)
            for (path in paths) {
                zip.putNextEntry(ZipEntry("pack/$path"))
                if (!path.endsWith('/') && !empty) zip.write(1)
            }
        }
    }.toByteArray().inputStream()

    @Test fun referencesUseExactSpellingsAndIllegalNamesFailEvenWithoutMatchingFiles() {
        for ((field, extra) in listOf(
            "icon" to loop + ""","icon":"missing?.png"""",
            "loop.file" to ""","loop":{"file":"media/clip.MP4"}""",
            "intro.file" to loop + ""","intro":{"file":"../intro.mp4"}""",
            "transition_loop.options.image" to loop + ""","transition_loop":{"options":{"image":"cover."}}""",
            "overlay.options.logo" to loop + ""","overlay":{"options":{"logo":"bad:logo.png"}}""",
            "overlay.options.elements[1].image" to loop +
                ""","overlay":{"type":"custom","options":{"elements":[{"text":"?"},{"image":"bad?.png"}]}}""",
            "overlay.options.elements[0].image" to loop +
                ""","overlay":{"options":{"elements":[{"image":"bad\\x.png"}]}}""",
            "overlay.options.asset" to loop + ""","overlay":{"type":"spine","options":{"asset":"bad?.spc8"}}""",
            "overlay.options.asset" to loop + ""","overlay":{"options":{"asset":"bad\\x.skel"}}""",
            "overlay.options.asset" to loop + ""","overlay":{"type":"spine","options":{"asset":"missing.spc8"}}""",
            "intro.file" to loop + ""","intro":{"enabled":true,"file":"missing.mp4"}""",
            "loop.file" to "",
            "loop.file" to ""","loop":{"file":""}""",
            "loop.file" to ""","loop":{"file":null}""",
            "loop.file" to ""","loop":{"file":"missing.mp4"}""",
            "loop.file" to ""","loop":{"file":"Media"}""",
        )) {
            config.writeText("""{"uuid":"unit","version":2$extra}""")
            val error = assertThrows(IllegalArgumentException::class.java) {
                payload(validUuid, "Media/clip.mp4").requireUploadable(batch)
            }
            assertTrue(error.message.orEmpty().contains("epconfig.json 中的 $field"))
            val importError = assertThrows(IllegalArgumentException::class.java) {
                ZipImport.import(temporary.root, archive("unit", "Media/clip.mp4", extra = extra))
            }
            assertEquals(error.message, importError.message)
            assertFalse(temporary.root.resolve("materials/unit").exists())
        }
        val good = ""","name":"显示名称: ? 字符","loop":{"file":"Media/clip.mp4"}"""
        ZipImport.import(temporary.root, archive("unit", "Media/clip.mp4", extra = good))
    }

    @Test fun mandatoryFilesMustContainDataAndOptionalImagesMayBeOmitted() {
        val empty = ""","loop":{"file":"empty.mp4"}"""
        config.writeText("""{"version":2,"uuid":"unit"$empty}""")
        val error = assertThrows(IllegalArgumentException::class.java) {
            payload(validUuid, "empty.mp4", size = 0).requireUploadable(batch)
        }
        assertTrue(error.message.orEmpty().contains("引用的文件为空"))
        val fromZip = assertThrows(IllegalArgumentException::class.java) {
            ZipImport.import(temporary.root, archive("unit", "empty.mp4", extra = empty, empty = true))
        }
        assertEquals(error.message, fromZip.message)
        val custom = loop + ""","overlay":{"type":"custom","options":{"elements":[{"text":"a:b?"},{"image":"x.png"}]}}"""
        ZipImport.import(temporary.root, archive("custom", "x.png", extra = custom))
        val spine = loop + ""","overlay":{"type":"spine","options":{"asset":"skin/model.spc8"}}"""
        ZipImport.import(temporary.root, archive("spine", "skin/model.spc8", extra = spine))
    }

    @Test fun zipValidatesEntriesBeforeSavingAndAcceptsExplicitAndImplicitSharedFolders() {
        val root = Files.createTempDirectory("material-zip").toFile()
        try {
            for (paths in listOf(arrayOf("../outside"), arrayOf("bad:/"), arrayOf("a//b"),
                arrayOf("icons/a.png", "Icons/b.png"), arrayOf("icons/a.png", "icons"),
                arrayOf("longfilename.txt", "LONGFI~1.TXT"))) {
                assertThrows(IllegalArgumentException::class.java) { ZipImport.import(root, archive("unit", *paths)) }
                assertFalse(root.resolve("materials/unit").exists())
            }
            assertThrows(IllegalArgumentException::class.java) { ZipImport.import(root, archive("invalid.")) }
            ZipImport.import(root, archive("unit", "icons/a.png", "icons/", "icons/b.png"))
            assertTrue(root.resolve("materials/unit/icons/b.png").isFile)
            assertThrows(IllegalArgumentException::class.java) { ZipImport.import(root, archive("Unit")) }
            assertTrue(root.resolve("materials/unit/icons/a.png").isFile)
            assertTrue(root.resolve("tmp").list().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }
}
