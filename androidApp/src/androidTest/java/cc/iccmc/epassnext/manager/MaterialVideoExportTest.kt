package cc.iccmc.epassnext.manager

import android.graphics.Rect
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.material.MaterialBuildRequest
import cc.iccmc.epassnext.manager.material.MaterialVideoExporter
import cc.iccmc.epassnext.manager.material.SegmentRequest
import cc.iccmc.epassnext.manager.material.ZipExport
import cc.iccmc.epassnext.manager.material.decodedCrop
import cc.iccmc.epassnext.manager.model.MaterialCropCalculator
import cc.iccmc.epassnext.manager.model.MaterialCropRect
import cc.iccmc.epassnext.manager.model.OverlayConfig
import cc.iccmc.epassnext.manager.model.OverlayType
import cc.iccmc.epassnext.manager.model.TransitionConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class MaterialVideoExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun mapsDisplayCropToVisibleDecoderPixels() {
        val visible = Rect(8, 4, 968, 544)
        val portrait = MaterialCropRect(540, 960, 60f, 120f, 270f, 480f)
        assertEquals(Rect(128, 214, 608, 484), portrait.decodedCrop(visible, 90))
        assertEquals(Rect(368, 64, 848, 334), portrait.decodedCrop(visible, 270))
        val landscape = portrait.copy(sourceWidth = 960, sourceHeight = 540, top = 20f)
        assertEquals(Rect(68, 24, 338, 504), landscape.decodedCrop(visible, 0))
        assertEquals(Rect(638, 44, 908, 524), landscape.decodedCrop(visible, 180))
    }

    @Test fun exportClipsAndCancel() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("materialFixture") == "true")
        val file = File(context.cacheDir, "material-test-input.mp4")
        val crop = MaterialCropCalculator.calculate(540, 960, .5f, .25f, .75f)
        val loop = SegmentRequest(Uri.fromFile(file), crop, 125, 1125)
        val intro = loop.copy(startMs = 250, endMs = 750)
        val badge = File(context.cacheDir, "test-badge.png")
        context.assets.open("material_editor/logo/starrail.png").use { input ->
            badge.outputStream().use { input.copyTo(it) }
        }
        val profile = OverlayConfig.Profile(
            OverlayType.StarRail, text = mapOf("name" to "测试", "group" to "列车"),
            images = mapOf("icon" to Uri.fromFile(badge), "logo" to Uri.fromFile(badge)), rating = 4,
        )
        val request = MaterialBuildRequest("片段测试", "", loop, intro, 500,
            TransitionConfig(), null, profile)
        val exporter = MaterialVideoExporter(context)
        val root = File(context.filesDir, "materials")
        val before = root.list().orEmpty().toSet()
        runBlocking {
            try {
                exporter.createMaterial(request) { _, p ->
                    if (p > 0.05f) throw CancellationException()
                }
                fail("导出未取消")
            } catch (_: CancellationException) {
                assertEquals(before, root.list().orEmpty().toSet())
            }
        }
        var last = 0f
        val id = runBlocking {
            exporter.createMaterial(request) { _, progress ->
                assertTrue(progress in last..1f)
                last = progress
            }
        }
        val dir = File(root, id)
        try {
            assertEquals(1f, last, 0f)
            val config = JSONObject(File(dir, "epconfig.json").readText())
            assertEquals(3, config.getInt("version"))
            assertEquals("720x1280", config.getString("screen"))
            val overlay = config.getJSONObject("overlay")
            assertEquals("starrail", overlay.getString("type"))
            val options = overlay.getJSONObject("options")
            assertEquals(4, options.getInt("rating"))
            assertEquals("列车", options.getString("group"))
            assertNotEquals(config.getString("icon"), options.getString("icon"))
            for (key in listOf("icon", "logo")) {
                assertTrue(File(dir, options.getString(key)).length() > 0)
            }
            assertEquals(500000L, config.getJSONObject("intro").getLong("duration"))
            assertTrue(File(dir, config.getString("icon")).length() > 0)
            checkVideo(File(dir, "loop.mp4"), 60)
            checkVideo(File(dir, "intro.mp4"), 30)
            val marks = File(dir, "marks").apply { mkdirs() }
            badge.copyTo(File(marks, "test.png"))
            val zip = File.createTempFile("material-export-", ".zip", context.cacheDir)
            try {
                ZipExport.exportToFile(context, id, zip)
                ZipFile(zip).use { archive ->
                    val expected = dir.walkTopDown().filter { it.isFile }
                        .map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
                    assertEquals(expected, archive.entries().asSequence().map { it.name }.toSet())
                    assertNotNull(archive.getEntry("epconfig.json"))
                    assertNotNull(archive.getEntry("marks/test.png"))
                }
            } finally {
                zip.delete()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun checkVideo(file: File, count: Int) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals("video/hevc", format.getString(MediaFormat.KEY_MIME))
            assertEquals(720, format.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(1280, format.getInteger(MediaFormat.KEY_HEIGHT))
            assertEquals(0, format.getInteger(MediaFormat.KEY_ROTATION, 0))
            extractor.selectTrack(0)
            assertTrue(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
            repeat(count) {
                assertEquals(it * 1_000_000.0 / 60, extractor.sampleTime.toDouble(), 20.0)
                extractor.advance()
            }
            assertEquals(-1L, extractor.sampleTime)
        } finally {
            extractor.release()
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val frame = checkNotNull(retriever.getFrameAtTime(0))
            assertEquals(720, frame.width)
            assertEquals(1280, frame.height)
            frame.recycle()
        } finally {
            retriever.release()
        }
        file.copyTo(File(context.cacheDir, "material-test-${file.name}"), overwrite = true)
    }
}
