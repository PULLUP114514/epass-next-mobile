package cc.iccmc.epassnext.manager.model

import android.net.Uri

data class MaterialVideoInfo(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int
)

enum class MaterialEditorTab(val title: String) {
    Trim("裁剪"),
    Intro("入场"),
    Transition("过渡"),
    Overlay("叠加")
}

data class VideoSegmentState(
    val videoInfo: MaterialVideoInfo? = null,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val cropScale: Float = 1f,
    val cropX: Float = 0.5f,
    val cropY: Float = 0.5f,
) {
    val cropRect: MaterialCropRect?
        get() = videoInfo?.let { info ->
            MaterialCropCalculator.calculate(
                sourceWidth = info.width,
                sourceHeight = info.height,
                scale = cropScale,
                xFraction = cropX,
                yFraction = cropY,
            )
        }
}

enum class SegmentTarget { Loop, Intro }

enum class TransitionType(val token: String, val title: String) {
    None("none", "无"),
    Fade("fade", "渐隐"),
    Move("move", "移动"),
    Swipe("swipe", "扫掠"),
}

data class TransitionConfig(
    val type: TransitionType = TransitionType.None,
    val durationMs: Long = 500L,
    val imageUri: Uri? = null,
    val backgroundColor: Long = 0xFF000000L,
)

enum class OverlayType(
    val token: String,
    val title: String,
    val accent: Long = 0xFFFFFFFFL,
    val labels: List<String> = emptyList(),
) {
    None("none", "无"),
    Image("image", "图片"),
    Arknights("arknights", "明日方舟"),
    BlueArchive("bluearchive", "蔚蓝档案", 0xFF72B3FCL),
    Endfield("endfield", "终末地", 0xFFFFDF16L),
    BangDream("bangdream", "BanG Dream!", 0xFFFF478CL, listOf("乐队", "乐器或分工", "演出编号", "舞台")),
    StarRail("starrail", "崩坏：星穹铁道", 0xFF83DBEAL, listOf("航线或阵营", "命途", "票号", "属性")),
    Manosaba("manosaba", "魔法少女的魔女审判", 0xFFB32649L, listOf("审判庭", "魔法", "档案编号", "印章短文")),
    Genshin("genshin", "原神", 0xFF93E5DBL, listOf("地区", "身份", "图鉴编号", "元素")),
    Zzz("zzz", "绝区零", 0xFFC4FF3DL, listOf("阵营", "定位", "录像带编号", "属性")),
    Wuwa("wuwa", "鸣潮", 0xFF7BF4F1L, listOf("组织", "职能", "频段编号", "属性")),
    Danganronpa("danganronpa_v3", "弹丸论破 V3", 0xFFFF2084L, listOf("班级", "才能", "学号", "状态"));

    val fields: Map<String, String>
        get() = when (this) {
            BlueArchive -> linkedMapOf(
                "family_reading" to "姓氏读音", "family_name" to "姓", "given_name" to "名",
                "english_name" to "英文名", "short_name" to "简称", "school" to "学校",
                "club" to "社团", "birthday" to "生日", "cv" to "声优",
            )
            Endfield -> linkedMapOf(
                "operator_name" to "干员名", "operator_code" to "副标题", "barcode_text" to "档案编号",
                "staff_text" to "台词", "aux_text" to "辅助说明",
            )
            else -> if (labels.isEmpty()) emptyMap() else linkedMapOf(
                "name" to "姓名", "alias" to "别名", "group" to labels[0], "role" to labels[1],
                "code" to labels[2], "tag" to labels[3], "quote" to "台词", "detail" to "补充说明",
            )
        }

    // 与 drm_app_neo 的 theme_image 和 fit_image 绘制框一致，避免设备再用最近邻缩小。
    fun markSize(key: String): Pair<Int, Int> = when (this) {
        BlueArchive -> when (key) {
            "club_logo" -> 224 to 116
            "school_logo" -> 160 to 132
            else -> 264 to 120
        }
        Endfield -> if (key == "logo") 160 to 68 else 98 to 98
        BangDream -> if (key == "logo") 172 to 88 else 64 to 52
        StarRail -> if (key == "logo") 112 to 52 else 64 to 64
        Manosaba -> if (key == "logo") 64 to 84 else 40 to 38
        Genshin -> if (key == "logo") 184 to 68 else 52 to 52
        Zzz -> if (key == "logo") 218 to 76 else 70 to 70
        Wuwa -> if (key == "logo") 168 to 86 else 64 to 64
        Danganronpa -> if (key == "logo") 164 to 96 else 76 to 76
        else -> error("该模板不使用资料徽标")
    }

    val marks: Map<String, String>
        get() = when (this) {
            BlueArchive -> mapOf("school_logo" to "校徽", "club_logo" to "社团徽标", "logo" to "作品标志")
            Endfield -> mapOf("operator_class_icon" to "职业图标", "logo" to "阵营标志")
            else -> mapOf("icon" to "图标", "logo" to "标志")
        }
}

/**
 * 预设的 logo 资源。运行时和导出时都从 app assets 直接读取。
 * assetPath 是相对 `app/src/main/assets/` 的路径。
 */
enum class LogoPreset(
    val token: String,
    val title: String,
    val assetPath: String,
) {
    Arknights("arknights", "明日方舟", "material_editor/logo/arknights.png"),
    Starrail("starrail", "崩坏：星穹铁道", "material_editor/logo/starrail.png"),
}

/**
 * 预设的干员职业图标（50x50）。
 */
enum class OperatorClassPreset(
    val token: String,
    val title: String,
    val assetPath: String,
) {
    Vanguard("vanguard", "先锋", "material_editor/class_icons/vanguard.png"),
    Guard("guard", "近卫", "material_editor/class_icons/guard.png"),
    Defender("defender", "重装", "material_editor/class_icons/defender.png"),
    Sniper("sniper", "狙击", "material_editor/class_icons/sniper.png"),
    Caster("caster", "术师", "material_editor/class_icons/caster.png"),
    Medic("medic", "医疗", "material_editor/class_icons/medic.png"),
    Supporter("supporter", "辅助", "material_editor/class_icons/supporter.png"),
    Specialist("specialist", "特种", "material_editor/class_icons/specialist.png"),
}

sealed class OverlayConfig {
    abstract val type: OverlayType

    data object None : OverlayConfig() {
        override val type: OverlayType = OverlayType.None
    }

    data class Image(
        val appearTimeMs: Long = 500L,
        // duration = 叠加图片从屏幕底部向上移动进入图层所用的时长
        val durationMs: Long = 500L,
        val imageUri: Uri? = null,
    ) : OverlayConfig() {
        override val type: OverlayType = OverlayType.Image
    }

    data class Profile(
        override val type: OverlayType,
        val appearTimeMs: Long = 500L,
        val text: Map<String, String> = emptyMap(),
        val images: Map<String, Uri> = emptyMap(),
        val color: Long = type.accent,
        val rating: Int = 0,
        val opaquePanel: Boolean = false,
    ) : OverlayConfig() {
        init {
            require(type.fields.isNotEmpty())
        }

        val fullImage get() = type == OverlayType.BlueArchive && "image" in images
        val imageKeys get() = if (fullImage) setOf("image") else type.marks.keys.intersect(images.keys)
    }

    data class Arknights(
        val appearTimeMs: Long = 500L,
        val operatorName: String = "OPERATOR",
        val operatorCode: String = "ARKNIGHT - UNK0",
        val barcodeText: String = "OPERATOR - ARKNIGHTS",
        val auxText: String = "Operator of Rhodes Island\nUndefined/Rhodes Island\n Hypergryph",
        val staffText: String = "STAFF",
        val color: Long = 0xFFFF0000L,
        val logoPreset: LogoPreset = LogoPreset.Arknights,
        val operatorClassPreset: OperatorClassPreset = OperatorClassPreset.Vanguard,
        val customLogo: Uri? = null,
        val customClassIcon: Uri? = null,
        /**
         * 左上 RHODES 区域的自定义文字（旋转 90°，72px Bebas Bold）。
         * 非空时替代默认的 top_left_rhodes.png 图案；写入 JSON 字段 `top_left_rhodes`。
         */
        val topLeftRhodesText: String = "",
        /**
         * 右上 BAR 自定义文字（旋转 90°，10px Bebas Bold）。
         * 空格分两段：前段 faux-bold，后段 regular；写入 JSON 字段 `top_right_bar_text`。
         */
        val topRightBarText: String = "",
    ) : OverlayConfig() {
        override val type: OverlayType = OverlayType.Arknights
    }
}

data class MaterialCropRect(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

enum class MaterialResolution(
    val width: Int,
    val height: Int,
    val screenName: String,
    val label: String,
) {
    R360(360, 640, "360x640", "360p"),
    R720(720, 1280, "720x1280", "720p");
}

object MaterialCropCalculator {
    private const val TARGET_ASPECT = 9f / 16f
    private const val MIN_CROP_SCALE = 0.25f

    fun calculate(
        sourceWidth: Int,
        sourceHeight: Int,
        scale: Float,
        xFraction: Float,
        yFraction: Float
    ): MaterialCropRect {
        require(sourceWidth > 0 && sourceHeight > 0) {
            "视频尺寸无效"
        }

        val sourceAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
        val (maxCropWidth, maxCropHeight) = if (sourceAspect > TARGET_ASPECT) {
            sourceHeight * TARGET_ASPECT to sourceHeight.toFloat()
        } else {
            sourceWidth.toFloat() to sourceWidth / TARGET_ASPECT
        }

        val boundedScale = scale.coerceIn(MIN_CROP_SCALE, 1f)
        val cropWidth = maxCropWidth * boundedScale
        val cropHeight = maxCropHeight * boundedScale
        val maxLeft = (sourceWidth - cropWidth).coerceAtLeast(0f)
        val maxTop = (sourceHeight - cropHeight).coerceAtLeast(0f)

        return MaterialCropRect(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            left = maxLeft * xFraction.coerceIn(0f, 1f),
            top = maxTop * yFraction.coerceIn(0f, 1f),
            width = cropWidth,
            height = cropHeight
        )
    }
}
