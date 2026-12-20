package cc.iccmc.epassnext.wireless

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StreetPassPageTest {
    @get:Rule val ui = createComposeRule()

    @Test fun refreshIconReloadsInboxAndIsDisabledUntilComplete() {
        val pass = StreetPass { command ->
            assertEquals("ble-pass-status", command)
            """{"mode":"auto","configured":false,"enabled":false,"confirmed":false,"peer_id":"","rf":"off","unread":0}"""
        }
        val finish = CompletableDeferred<Unit>()
        var reads = 0
        ui.setContent {
            MaterialTheme {
                ConnectedStreetPass(pass) {
                    reads++
                    if (reads > 1) finish.await()
                    EncounterInbox()
                }
            }
        }
        ui.onNodeWithText("擦身通信").assertIsDisplayed()
        ui.onNodeWithText("刷新").assertDoesNotExist()
        val refresh = ui.onNodeWithContentDescription("刷新")
        refresh.assertIsDisplayed().assertIsEnabled().performClick()
        refresh.assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(2, reads)
            finish.complete(Unit)
        }
        refresh.assertIsEnabled()
    }

    @Test fun refreshDistinguishesEmptyBrokenMixedAndRecoveredInboxes() {
        val pass = StreetPass {
            """{"mode":"auto","configured":false,"enabled":false,"confirmed":false,"peer_id":"","rf":"off","unread":0}"""
        }
        val good = """{"peer_id":"0102030405060708","name":"可读名片"}"""
        val bad = """{"peer_id":"bad","name":"无效名片"}"""
        val tail = good.dropLast(2)
        val samples = listOf("", "$bad\n$tail", "$bad\n$good\n$tail", good).iterator()
        ui.setContent {
            MaterialTheme { ConnectedStreetPass(pass) { parseEncounters(samples.next().encodeToByteArray()) } }
        }
        val refresh = ui.onNodeWithContentDescription("刷新")
        val empty = ui.onNodeWithText("暂无名片", substring = true)
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("暂无名片", substring = true))
        empty.assertIsDisplayed()
        refresh.performClick()
        list.performScrollToNode(hasText("名册中全部 2 条记录无法解析", substring = true))
        empty.assertDoesNotExist()
        refresh.performClick()
        list.performScrollToNode(hasText("另有 2 条记录无法解析。末行可能尚未写完", substring = true))
        list.performScrollToNode(hasText("可读名片"))
        refresh.performClick()
        list.performScrollToNode(hasText("擦身名册 · 1"))
        ui.onNodeWithText("无法解析", substring = true).assertDoesNotExist()
    }

    @Test fun firstActivationCanBeCancelledAndOnlyNeedsConfirmationOnce() {
        val card = PassCard(newPassId(), "测试", "", byteArrayOf(0, 0))
        val changes = mutableListOf<String>()
        var enabled = false
        val pass = StreetPass { command ->
            if (command == "ble-pass-read 0") {
                val bytes = card.encode()
                "${bytes.size} " + Base64.getEncoder().encodeToString(bytes)
            } else {
                if (command.startsWith("ble-pass-enable ")) {
                    changes += command
                    enabled = command.startsWith("ble-pass-enable on")
                } else assertEquals("ble-pass-status", command)
                """{"mode":"auto","configured":true,"enabled":$enabled,"confirmed":${changes.isNotEmpty()},"peer_id":"${card.id}","rf":"off","unread":0}"""
            }
        }
        ui.setContent { MaterialTheme { ConnectedStreetPass(pass) { EncounterInbox() } } }
        val master = ui.onNodeWithText("擦身总开关")
        master.assertIsOff().performClick()
        ui.onNodeWithText("请文明用语", substring = true).assertExists()
        ui.onNodeWithText("暂不开启").performClick()
        ui.runOnIdle { assertEquals(emptyList<String>(), changes) }
        master.assertIsOff().performClick()
        ui.onNodeWithText("我已知晓，开启").performClick()
        master.assertIsOn().performClick()
        master.assertIsOff().performClick()
        master.assertIsOn()
        ui.runOnIdle {
            assertEquals(listOf("ble-pass-enable on confirm", "ble-pass-enable off", "ble-pass-enable on"), changes)
        }
    }

    @Test fun firstCardDoesNotEnableStreetPass() {
        val staged = mutableListOf<Byte>()
        var committed = false
        val pass = StreetPass { command ->
            val args = command.split(' ')
            when (args.first()) {
                "ble-pass-status" -> """{"mode":"auto","configured":false,"enabled":false,"confirmed":false,"peer_id":"","rf":"off","unread":0}"""
                "ble-pass-put" -> {
                    staged.addAll(Base64.getDecoder().decode(args[2].removePrefix("b64:")).toList())
                    """{"staged":${staged.size}}"""
                }
                "ble-pass-commit" -> {
                    assertEquals(2, args.size)
                    val card = PassCard.decode(staged.toByteArray())
                    committed = true
                    """{"mode":"auto","configured":true,"enabled":false,"confirmed":false,"peer_id":"${card.id}","rf":"off","unread":0}"""
                }
                "ble-pass-read" -> "${staged.size} " + Base64.getEncoder().encodeToString(staged.toByteArray())
                else -> error(command)
            }
        }
        ui.setContent { MaterialTheme { ConnectedStreetPass(pass) { EncounterInbox() } } }
        ui.onNodeWithText("制作名片").performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("我的草稿")
        ui.onNodeWithText("写入名片").performClick()
        ui.onNodeWithText("暂不开启").assertDoesNotExist()
        ui.onNodeWithText("擦身总开关").assertIsOff()
        ui.onNodeWithText("编辑名片").assertExists()
        ui.runOnIdle { assertEquals(true, committed) }
    }

    @Test fun paintedBadgeIsStagedOnlyAfterExplicitWriteAndReadBack() {
        val original = PassCard(newPassId(), "画师", "试画", byteArrayOf(0, 0))
        var saved = original.encode()
        val staged = mutableListOf<Byte>()
        var readback = false
        val status = """{"mode":"auto","configured":true,"enabled":false,"confirmed":false,"peer_id":"${original.id}","rf":"off","unread":0}"""
        val pass = StreetPass { command ->
            val args = command.split(' ')
            when (args.first()) {
                "ble-pass-status" -> status
                "ble-pass-read" -> {
                    val chunk = saved.drop(args[1].toInt()).take(108).toByteArray()
                    if (staged.isNotEmpty()) readback = true
                    "${saved.size} " + Base64.getEncoder().encodeToString(chunk)
                }
                "ble-pass-put" -> {
                    assertEquals(staged.size, args[1].toInt())
                    staged.addAll(Base64.getDecoder().decode(args[2].removePrefix("b64:")).toList())
                    """{"staged":${staged.size}}"""
                }
                "ble-pass-commit" -> {
                    assertEquals(staged.size, args[1].toInt())
                    saved = staged.toByteArray()
                    status
                }
                else -> error(command)
            }
        }
        ui.setContent { MaterialTheme { ConnectedStreetPass(pass) { EncounterInbox() } } }
        ui.onNodeWithText("编辑名片").performClick()
        ui.onNodeWithText("像素画编辑器").performScrollTo().performClick()
        ui.onNodeWithContentDescription("32 × 32 像素画布").performTouchInput { click(center / 32f) }
        ui.onNodeWithText("完成").performClick()
        ui.runOnIdle { assertEquals(0, staged.size) }
        ui.onNodeWithText("写入名片").performClick()
        ui.onNodeWithText("写入名片").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(true, readback)
            val result = PassCard.decode(saved)
            assertEquals(original.id, result.id)
            assertEquals(original.bio, result.bio)
            assertArrayEquals(presetBadge(0).badgeLine(0, 0, 2), result.icon)
        }
    }

    @Test fun editsCardSeparatelyFromModeAndShowsInbox() {
        var encoded: String? = null
        val library = BadgeLibrary({ encoded }) { encoded = it }
        val card = PassCard(newPassId(), "本机昵称", "测试签名", byteArrayOf(2, 0))
        var mode = "auto"
        val pass = StreetPass { command ->
            when {
                command == "ble-pass-read 0" -> {
                    val bytes = card.encode()
                    "${bytes.size} " + Base64.getEncoder().encodeToString(bytes)
                }
                else -> {
                    if (command.startsWith("ble-pass-mode ")) mode = command.substringAfter(' ')
                    else assertEquals("ble-pass-status", command)
                    """{"mode":"$mode","configured":true,"enabled":true,"confirmed":true,"peer_id":"${card.id}","rf":"L3","unread":0}"""
                }
            }
        }
        ui.setContent {
            MaterialTheme {
                ConnectedStreetPass(pass, library) {
                    EncounterInbox(listOf(Encounter(card.copy(id = newPassId(), name = "擦身好友"), 1, 2, -67)))
                }
            }
        }
        ui.onNodeWithText("本机昵称").assertExists()
        ui.onNodeWithText("当前暂停广播").assertExists()
        ui.onNodeWithText("仅开机").performClick()
        ui.onNodeWithText("仅开机").assertIsSelected()
        ui.onNodeWithText("编辑名片").performClick()
        ui.onNodeWithText("像素画编辑器").performScrollTo().performClick()
        ui.onNodeWithContentDescription("32 × 32 像素画布").performTouchInput { click(center / 32f) }
        ui.onNodeWithText("完成").performClick()
        ui.onNodeWithText("153 B", substring = true).assertExists()
        ui.onNodeWithText("选择徽章").performClick()
        ui.onNodeWithText("莱茵生命").performClick()
        ui.onNodeWithText("莱茵生命").performClick()
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("热水壶"))
        ui.onNodeWithText("热水壶").performClick()
        ui.onNodeWithText("热水壶").assertExists()
        ui.onNodeWithText("换一个匿名 ID").performScrollTo().performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText(card.id).assertExists()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("擦身好友"))
        ui.onNodeWithText("擦身好友").assertIsDisplayed()
        ui.onNodeWithText("保存到徽章库").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("来自名册")
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("已收藏 · 来自名册").assertExists()
        ui.runOnIdle {
            assertArrayEquals(presetBadge(2), library.badges.single().image)
        }
    }

    @Test fun staleRenameDialogReportsConflictWithoutChangingTheOtherWindow() {
        var encoded: String? = null
        val library = BadgeLibrary({ encoded }) { encoded = it }
        library.add("初始图", presetBadge(3))
        val other = BadgeLibrary({ encoded }) { encoded = it }
        ui.setContent { MaterialTheme { BadgePicker(library, onDismiss = {}) } }
        ui.onNodeWithText("管理").performClick()
        ui.onNodeWithText("初始图").performClick()
        ui.onNodeWithText("重命名").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("旧窗口")
        ui.runOnIdle { assertEquals(true, other.rename(other.badges.single(), "其他窗口")) }
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("徽章库已更新").assertIsDisplayed()
        ui.onNodeWithText("知道了").performClick()
        ui.onNodeWithText("其他窗口").assertIsDisplayed()
        ui.runOnIdle {
            other.refresh()
            assertEquals("其他窗口", other.badges.single().name)
        }
    }

    @Test fun newBadgeCanBeNamedReorderedRenamedAndDeleted() {
        var encoded: String? = null
        val library = BadgeLibrary({ encoded }) { encoded = it }
        library.add("初始图", presetBadge(3))
        ui.setContent { MaterialTheme { BadgePicker(library, onDismiss = {}) } }
        ui.onNodeWithText("新建").performClick()
        ui.onNodeWithContentDescription("32 × 32 像素画布").performTouchInput { click(center) }
        ui.onNodeWithText("下一步").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("新画稿")
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("新画稿").performTouchInput { longClick() }
        ui.onNodeWithText("前移").performClick()
        ui.runOnIdle { assertEquals("新画稿", library.badges.first().name) }
        ui.onNodeWithText("重命名").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("改个名")
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("管理").performClick()
        ui.onNodeWithText("改个名").performClick()
        ui.onNodeWithText("删除").performClick()
        ui.onNodeWithText("确认删除").performClick()
        ui.runOnIdle { assertEquals("初始图", library.badges.single().name) }
    }
}
