package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.OverlayConfig
import cc.iccmc.epassnext.manager.model.OverlayType
import org.junit.Assert.*
import org.junit.Test

class OpinfoTest {
    @Test fun fitsWholeMarkFromOriginalAtEachDestination() {
        assertEquals(100 to 50, fittedSize(800, 400, arkClassBox, true))
        assertEquals(112 to 112, fittedSize(512, 512, arkLogoBox, false))
        assertEquals(150 to 70, fittedSize(150, 70, arkLogoBox, false))
        assertEquals(132 to 132, fittedSize(510, 510, OverlayType.BlueArchive.markSize("school_logo"), true))
        assertEquals(218 to 73, fittedSize(900, 300, OverlayType.Zzz.markSize("logo"), true))
        assertEquals(1 to 98, fittedSize(1, 1024, OverlayType.Endfield.markSize("operator_class_icon"), true))
    }

    @Test fun profileMarksUseDevicePixels() {
        assertEquals(160 to 132, OverlayType.BlueArchive.markSize("school_logo"))
        assertEquals(224 to 116, OverlayType.BlueArchive.markSize("club_logo"))
        assertEquals(264 to 120, OverlayType.BlueArchive.markSize("logo"))
        assertEquals(98 to 98, OverlayType.Endfield.markSize("operator_class_icon"))
        assertEquals(40 to 38, OverlayType.Manosaba.markSize("icon"))
        assertEquals(218 to 76, OverlayType.Zzz.markSize("logo"))
    }

    @Test fun writesOnlyFieldsUnderstoodByEachTemplate() {
        val profiles = OverlayType.entries.filter { it.fields.isNotEmpty() }
        assertEquals(9, profiles.size)
        val all = profiles.flatMap { it.fields.keys }.associateWith { "资料" }
        for (type in profiles) {
            val config = OverlayConfig.Profile(type, 350, all, rating = 5, opaquePanel = true)
            val overlay = config.toOverlayJson(emptyMap())
            assertEquals(type.token, overlay.getString("type"))
            val options = overlay.getJSONObject("options")
            assertEquals(350000L, options.getLong("appear_time"))
            assertTrue(options.getString("color").matches(Regex("#[A-F0-9]{6}")))
            for (key in all.keys) assertEquals(key in type.fields, options.has(key))
            assertEquals(type == OverlayType.Endfield, options.optBoolean("opaque_panel"))
            assertEquals(if (type.labels.isEmpty()) 0 else 5, options.optInt("rating"))
        }
    }

    @Test fun rejectsInvalidTimesAndRatings() {
        val profile = OverlayConfig.Profile(OverlayType.Genshin)
        assertThrows(IllegalArgumentException::class.java) { profile.copy(appearTimeMs = 0).toOverlayJson(emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(rating = 6).toOverlayJson(emptyMap()) }
    }
}
