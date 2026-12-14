package cc.iccmc.epassnext.design

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

fun deviceIdentityController(dark: Boolean, status: String): UIViewController = ComposeUIViewController {
    DeviceIdentity(if (dark) NextDesign.sableOps else NextDesign.loneTrail, status)
}
