package cc.iccmc.epassnext.manager.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Image
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    object Home : Screen("home", "设备", Icons.Default.Home)
    object Materials : Screen("materials", "素材", Icons.Default.Folder)
    object StreetPass : Screen("streetpass", "擦身通信", Icons.Default.SwapHoriz)
    object Apps : Screen("apps", "应用", Icons.Default.Apps)
    object MaterialEditor : Screen("materials/editor", "新建素材", Icons.Default.Folder)
    object DispImg : Screen("dispimg", "扩列图", Icons.Default.Image)
}
