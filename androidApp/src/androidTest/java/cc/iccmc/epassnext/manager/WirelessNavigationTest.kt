package cc.iccmc.epassnext.manager

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class WirelessNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun deviceToolsAndPackagePagesOfferWirelessConnectionsOnly() {
        ui.onNodeWithText("无线连接").assertIsDisplayed()
        ui.onNodeWithText("无线终端").assertExists()
        ui.onNodeWithText("文件管理").assertExists()
        for (title in listOf("蓝牙文件", "Wi-Fi 文件", "常用工具", "实时日志", "诊断采集", "扩列图编辑", "投屏时使用蓝牙键鼠"))
            ui.onNodeWithText(title).assertDoesNotExist()
        ui.onNodeWithText("USB", substring = true).assertDoesNotExist()
        ui.onNodeWithText("手机投屏").performScrollTo().performClick()
        ui.onNodeWithText("投屏时使用蓝牙键鼠").performClick()
        ui.onNodeWithText("停止投屏时自动断开键鼠", substring = true).assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("调试工具").performScrollTo().performClick()
        ui.onNodeWithText("实时日志").assertExists()
        ui.onNodeWithText("诊断采集").assertExists()
        ui.onNodeWithText("强制校时").assertExists()
        ui.onNodeWithText("进入 FEL").assertDoesNotExist()
        ui.onNodeWithText("进入救援桥").assertDoesNotExist()
        ui.onNodeWithText("返回").performClick()
        ui.onNodeWithText("系统更新").performScrollTo().performClick()
        ui.onNodeWithText("请通过蓝牙连接通行证。").assertExists()
        ui.onNodeWithText("应用").performClick()
        ui.onNodeWithText("应用管理").assertExists()
        ui.onNodeWithText("请通过蓝牙连接通行证。").assertExists()
        ui.onNodeWithText("USB", substring = true).assertDoesNotExist()
    }

    @Test fun settingsStreetPassAndCardEditorHaveSeparateEntrances() {
        ui.onNodeWithText("ePass 设置").performScrollTo().performClick()
        ui.onNodeWithText("选择蓝牙设备").assertExists()
        ui.onNodeWithText("无线网络").assertExists()
        ui.onNodeWithText("飞行模式").assertDoesNotExist()
        ui.onNodeWithText("返回").performClick()
        ui.onNodeWithText("擦身通信").performClick()
        ui.onNodeWithText("名片由附近的通行证离线交换", substring = true).assertExists()
        ui.onNodeWithText("打开徽章库").performClick()
        ui.onNodeWithText("新建").performClick()
        ui.onNodeWithContentDescription("32 × 32 像素画布").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithText("扩列图").performClick()
        ui.onNodeWithText("选择蓝牙设备").assertExists()
        ui.onNodeWithText("名片文字").assertDoesNotExist()
        ui.onNodeWithText("设备").performClick()
        ui.onNodeWithText("文件管理").performScrollTo().performClick()
        ui.onNodeWithText("选择蓝牙设备").assertExists()
    }
}
