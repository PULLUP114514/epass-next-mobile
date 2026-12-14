package cc.iccmc.epassnext.wireless

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class BadgePixelsTest {
    private val blank = packBadge(intArrayOf(0x0000, 0xf800, 0x07e0, 0x001f)) { _, _ -> 0 }

    @Test fun allPresetsSurviveCardEncodingAndHaveDistinctArtwork() {
        assertEquals(24, badgePresets.size)
        val images = badgePresets.indices.map { index ->
            val id = byteArrayOf(index.toByte(), 0)
            val card = PassCard(newPassId(), "博士", "", id)
            val image = expandBadge(PassCard.decode(card.encode()).icon)
            assertArrayEquals(presetBadge(index), image)
            assertEquals(264, image.size)
            assertEquals(4, (0..1023).map { image.badgeIndex(it) }.distinct().size)
            image.drop(8)
        }
        assertEquals(badgePresets.size, images.distinct().size)
        assertArrayEquals(presetBadge(0), expandBadge(byteArrayOf(1, 1)))
    }

    @Test fun wireOrderAndPaletteMatchPassCard() {
        val badge = packBadge(intArrayOf(0x1234, 0xf800, 0x07e0, 0x001f)) { x, _ -> x % 4 }
        assertEquals(264, badge.size)
        assertArrayEquals(byteArrayOf(0x34, 0x12), badge.copyOf(2))
        assertTrue(badge.drop(8).all { it.toInt() == 0x1b })
        assertEquals(0xffff0000.toInt(), badge.badgeColor(1))
        assertEquals(0xff00ff00.toInt(), badge.badgeColor(2))
        assertEquals(0xff0000ff.toInt(), badge.badgeColor(3))
        val next = badge.withBadgeColor(2, 0xffffcc00.toInt())
        assertArrayEquals(badge.copyOfRange(8, 264), next.copyOfRange(8, 264))
        assertEquals(0xfe60, rgb565(next.badgeColor(2)))
        val card = PassCard(newPassId(), "像".repeat(16), "签".repeat(51), next)
        assertArrayEquals(next, PassCard.decode(card.encode()).icon)
    }

    @Test fun quickStrokesAreContinuousAndStayInsideCanvas() {
        val line = blank.badgeLine(1023, 0, 2)
        assertEquals(32, (0..1023).count { line.badgeIndex(it) == 2 })
        repeat(32) { assertEquals(2, line.badgeIndex(33 * it)) }
        val across = line.badgeLine(0, 31, 1)
        repeat(32) { assertEquals(1, across.badgeIndex(it)) }
        assertEquals(0, across.badgeIndex(32))
        assertEquals(2, across.badgeIndex(33))
        assertEquals(0, blank.badgeIndex(0))
        assertThrows(IllegalArgumentException::class.java) { blank.badgeLine(0, 1024, 2) }
    }

    @Test fun fillHonorsBoundariesAndDistinctSlotsWithIdenticalColors() {
        val split = blank.withBadgeColor(1, blank.badgeColor(0)).badgeLine(15, 1007, 1)
        val filled = split.badgeFill(0, 3)
        assertEquals(480, (0..1023).count { filled.badgeIndex(it) == 3 })
        assertEquals(1, filled.badgeIndex(1007))
        assertEquals(0, filled.badgeIndex(31))
        val corner = blank.badgeLine(1, 1, 2).badgeLine(32, 32, 2).badgeFill(0, 3)
        assertEquals(0, corner.badgeIndex(33))
        assertTrue(blank.badgeFill(0, 3).drop(8).all { it == (-1).toByte() })
    }

    @Test fun symmetryMirrorsBothCoordinatesWithoutChangingTheOriginal() {
        val painted = blank.drawMirrored(true, true) { mask -> badgeLine(34 xor mask, 34 xor mask, 3) }
        assertEquals(listOf(34, 61, 962, 989), (0..1023).filter { painted.badgeIndex(it) == 3 })
        assertEquals(0, blank.badgeIndex(34))
    }

    @Test fun transformationsPreserveExactPaletteAndPixelIndices() {
        val original = Random(42).nextBytes(264)
        var result = original
        repeat(4) { result = result.remapBadge { x, y -> (31 - x) * 32 + y } }
        assertArrayEquals(original, result)
        repeat(2) { result = result.remapBadge { x, y -> y * 32 + 31 - x } }
        assertArrayEquals(original, result)
    }

    @Test fun undoBranchesOnlyOnActualChanges() {
        val preset = byteArrayOf(2, 0)
        val history = BadgeHistory(preset)
        val paint = history.commit(blank.badgeLine(0, 31, 2))
        val before = paint.undo()
        assertSame(before, before.commit(before.image.copyOf()))
        assertArrayEquals(presetBadge(2), before.image)
        assertArrayEquals(paint.image, before.redo().image)
        assertFalse(before.commit(blank).canRedo)
        var many = history
        repeat(100) { many = many.commit(many.image.badgeLine(it, it, it % 2 + 2)) }
        assertEquals(65, many.frames.size)
        assertArrayEquals(byteArrayOf(2, 0), preset)
    }

    @Test fun zoomPreservesFocusAndPanClampsToPaintedArea() {
        val view = BadgeViewport()
        val focus = Offset(.26f, .63f)
        val zoom = view.transform(focus, Offset.Zero, 3f)
        assertEquals(view.cell(focus), zoom.cell(focus))
        assertEquals(0, zoom.transform(focus, Offset(10f, 10f), 1f).cell(Offset.Zero))
        assertEquals(1023, zoom.transform(focus, Offset(-10f, -10f), 1f).cell(Offset(1f, 1f)))
        assertEquals(1f, zoom.transform(focus, Offset.Zero, .001f).zoom)
    }
}
