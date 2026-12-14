package cc.iccmc.epassnext.design

data class NextPalette(
    val page: Long, val panel: Long, val inset: Long,
    val ink: Long, val muted: Long, val rule: Long,
    val action: Long, val actionText: Long, val actionInk: Long, val actionTint: Long,
    val data: Long, val ok: Long, val warning: Long, val danger: Long, val dangerTint: Long,
)

object NextDesign {
    val loneTrail = NextPalette(
        page = 0xfff3ede2, panel = 0xfffbf8f2, inset = 0xffe9e1d3,
        ink = 0xff14130f, muted = 0xff6b665a, rule = 0xffbdb6a6,
        action = 0xffe8722a, actionText = 0xff14130f, actionInk = 0xff8e3a11, actionTint = 0xfffbe3ce,
        data = 0xff2e5f92, ok = 0xff2e5f92, warning = 0xff9e7717, danger = 0xff8a2419, dangerTint = 0xfff2cfc7,
    )
    val sableOps = NextPalette(
        page = 0xff0a0d13, panel = 0xff0f131b, inset = 0xff141924,
        ink = 0xffeef1f5, muted = 0xffaeb9c7, rule = 0xff3d4a61,
        action = 0xffffa11f, actionText = 0xff05070a, actionInk = 0xffffb951, actionTint = 0xff332614,
        data = 0xff7cbeff, ok = 0xff66d9b3, warning = 0xffffb951, danger = 0xfff0666f, dangerTint = 0xff401b24,
    )
}
