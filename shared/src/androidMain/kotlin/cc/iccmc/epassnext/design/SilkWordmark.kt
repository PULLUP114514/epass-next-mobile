package cc.iccmc.epassnext.design

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import cc.iccmc.epassnext.shared.R

@Composable
internal actual fun SilkWordmark(modifier: Modifier) {
    Image(painterResource(R.drawable.epass_next_silk), contentDescription = "ePass Next", modifier = modifier)
}
