package cc.iccmc.epassnext.wireless

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class BadgeLibraryTest {
    @Test fun customAndPresetBadgesSurviveReopening() {
        var data: String? = null
        fun load() = BadgeLibrary(data, null) { data = it }
        val lib = load()
        val first = blankBadge().badgeLine(0, 1023, 2)
        val original = first.copyOf()
        lib.add(" 草稿 ", first)
        first.fill(0)
        lib.add("热水壶", byteArrayOf(14, 0))
        assertArrayEquals(original, lib.badges.first().image)
        assertEquals("热水壶", lib.find(presetBadge(14))?.name)
        assertThrows(IllegalArgumentException::class.java) { lib.add("另存", presetBadge(14)) }
        assertThrows(IllegalArgumentException::class.java) { lib.rename(0, " 热水壶 ") }
        assertThrows(IllegalArgumentException::class.java) { lib.rename(0, " ") }
        lib.move(1, 0)
        lib.rename(1, "新名字")
        val loaded = load()
        assertEquals(listOf("热水壶", "新名字"), loaded.badges.map { it.name })
        assertArrayEquals(presetBadge(14), loaded.badges.first().image)
        loaded.delete(0)
        assertArrayEquals(original, load().badges.single().image)
    }

    @Test fun legacyDrawingIsKeptAndBadDataCannotBeOverwritten() {
        val legacy = Base64.getEncoder().encodeToString(blankBadge())
        val lib = BadgeLibrary(null, legacy) {}
        assertArrayEquals(blankBadge(), lib.badges.single().image)
        val bad = BadgeLibrary("broken", legacy) { fail() }
        assertFalse(bad.readable)
        assertThrows(IllegalStateException::class.java) { bad.add("画稿", blankBadge()) }
    }
}
