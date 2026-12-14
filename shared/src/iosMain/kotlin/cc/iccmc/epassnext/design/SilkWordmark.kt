package cc.iccmc.epassnext.design

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UIViewContentMode

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun SilkWordmark(modifier: Modifier) {
    UIKitView(
        factory = {
            UIImageView(image = UIImage.imageNamed("epass_next_silk")).apply {
                contentMode = UIViewContentMode.UIViewContentModeScaleAspectFit
            }
        },
        modifier = modifier.semantics { contentDescription = "ePass Next" },
    )
}
