package cc.iccmc.epassnext.manager.material

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class OnlineCatalogTest {
    @Test fun downloadingEvenTheLastByteDoesNotCompleteImport() {
        assertEquals(0f, OnlineCatalog.downloadProgress(0, 300), 0f)
        assertEquals(0.45f, OnlineCatalog.downloadProgress(150, 300), 0f)
        assertEquals(0.9f, OnlineCatalog.downloadProgress(300, 300), 0f)
    }

    private val id = "174b8bad-e594-4546-8432-38316cc01b93"
    private val row = """{
        "uuid":"$id","name":"测试","version":3,"badges":["高清重制","蔚蓝档案"],
        "overlay":{"type":"bluearchive","options":{"school":"Trinity","club":"图书馆"}},
        "poster":"previews/$id.jpg","preview":"previews/$id.mp4",
        "download_url":"https://epassfile.slstudio.top/assets_next/$id.zip",
        "sha256":"${"a".repeat(64)}","bytes":123456
    }"""

    @Test fun catalogHasDownloadSizeAndProfile() {
        val item = OnlineCatalog.parse("[$row]").single()
        assertEquals(123456L, item.bytes)
        assertTrue(item.search.contains("trinity"))
        assertTrue(item.fields.contains("图书馆"))
        assertTrue(item.preview.endsWith("/operators/next/previews/$id.mp4"))
    }

    @Test fun rejectsInvalidEntries() {
        for (bad in listOf("$row,$row", row.replace("previews/", "../"),
            row.replace("assets_next/", "assets/"), row.replace("123456", "-1"))) {
            assertThrows(IllegalArgumentException::class.java) { OnlineCatalog.parse("[$bad]") }
        }
    }

    @Test fun nestedFilesCountTowardLocalSize() {
        val dir = Files.createTempDirectory("next-operator").toFile()
        try {
            val cfg = dir.resolve("epconfig.json").apply { writeText(row) }
            dir.resolve("marks").mkdir()
            dir.resolve("marks/logo.png").writeBytes(ByteArray(14))
            val info = EpConfig.parseWithFiles(dir)
            assertEquals(cfg.length() + 14, info.bytes)
            assertTrue(info.files.any { it.name == "marks/logo.png" })
            assertThrows(IllegalArgumentException::class.java) { EpConfig.parse(row.replace("version\":3", "version\":4")) }
        } finally {
            dir.deleteRecursively()
        }
    }
}
