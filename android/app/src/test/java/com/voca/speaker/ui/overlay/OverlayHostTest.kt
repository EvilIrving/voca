package com.voca.speaker.ui.overlay

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.ui.component.VocaAnchorPositionProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayHostTest {

    @Test
    fun `普通轻提示依次替换且忽略空白文案`() {
        val center = NoticeCenter()
        assertNull(center.current.value)

        center.show("   ")
        assertNull(center.current.value)

        center.show("已复制", durationMs = 2_400L)
        val first = requireNotNull(center.current.value)
        assertEquals("已复制", first.message)
        assertFalse(first.hasAction)
        assertEquals(2_400L, first.durationMs)

        center.show("已收进生词本")
        val second = requireNotNull(center.current.value)
        assertEquals("已收进生词本", second.message)
        assertNotEquals(first.id, second.id)

        // 旧提示的延迟回收不会误删新提示。
        center.dismiss(first.id)
        assertEquals(second.id, center.current.value?.id)

        center.dismiss(second.id)
        assertNull(center.current.value)
    }

    @Test
    fun `带动作提示抢占普通提示，期间到达的普通提示排队且不打断撤销窗`() {
        val center = NoticeCenter()
        center.show("麦克风已授权")
        val plainId = requireNotNull(center.current.value).id

        center.showAction("已删除生词", "撤销", durationMs = 5_000L) {}
        val action = requireNotNull(center.current.value)
        assertEquals("已删除生词", action.message)
        assertEquals("撤销", action.actionLabel)
        assertTrue(action.hasAction)
        assertNotEquals(plainId, action.id)

        // 撤销窗展示期间到达多条普通提示，保留最新一条待播而不抢占。
        center.show("旧状态")
        center.show("同步完成")
        assertEquals(action.id, center.current.value?.id)

        center.dismiss(action.id)
        val promoted = requireNotNull(center.current.value)
        assertEquals("同步完成", promoted.message)
        assertFalse(promoted.hasAction)
    }

    @Test
    fun `triggerAction 仅执行一次回调、自动收起并允许回调内重入新提示`() {
        val center = NoticeCenter()
        var undoCount = 0
        center.showAction("已删除生词", "撤销") {
            undoCount += 1
            center.show("已恢复生词")
        }
        val actionId = requireNotNull(center.current.value).id

        center.triggerAction(actionId)
        // 连点两次不会重复执行撤销回调。
        center.triggerAction(actionId)

        assertEquals(1, undoCount)
        assertEquals("已恢复生词", center.current.value?.message)
        assertFalse(center.current.value!!.hasAction)
    }

    @Test
    fun `无参 dismiss 同时清空当前与排队中的提示，空动作标签回退为普通提示`() {
        val center = NoticeCenter()
        center.showAction("已删除生词", "撤销") {}
        center.show("排队提示")

        center.dismiss()
        assertNull(center.current.value)

        center.showAction("仅展示正文", "   ") {}
        val fallback = requireNotNull(center.current.value)
        assertEquals("仅展示正文", fallback.message)
        assertFalse(fallback.hasAction)
    }

    @Test
    fun `OverlayController 互斥承载弹窗并正确切换 Confirm 忙碌态`() {
        val controller = OverlayController()
        assertNull(controller.activeModal.value)

        val confirm = VocaModal.Confirm(
            title = "删除托管账号",
            body = "user@example.com",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {},
        )
        controller.show(confirm)
        assertEquals(confirm, controller.activeModal.value)

        controller.updateBusy(true)
        val busyConfirm = controller.activeModal.value as VocaModal.Confirm
        assertTrue(busyConfirm.busy)
        // 忙碌态期间拒绝界面层误触关闭，完成异步操作后可由程序显式关闭。
        assertFalse(controller.requestDismiss())
        assertNotNull(controller.activeModal.value)

        controller.updateBusy(false)
        assertTrue(controller.requestDismiss())
        assertNull(controller.activeModal.value)

        // 空状态或非 Confirm 弹窗调用 updateBusy 安全无副作用。
        controller.updateBusy(true)
        assertNull(controller.activeModal.value)

        val editor = VocaModal.TextEditor(
            title = "重命名会话",
            initialText = "咖啡店点单",
            placeholder = "会话名称",
            singleLine = true,
            maxLength = 40,
            onConfirm = {},
        )
        controller.show(editor)
        controller.updateBusy(true)
        assertEquals(editor, controller.activeModal.value)

        val replacement = VocaModal.Confirm(title = "退出", confirmLabel = "确认", onConfirm = {})
        controller.show(replacement)
        assertEquals(replacement, controller.activeModal.value)
        assertTrue(controller.requestDismiss())
        assertNull(controller.activeModal.value)
    }

    @Test
    fun `BlockingNotice 不可被用户收起或被普通弹窗抢占，仅支持替换或程序关闭`() {
        val controller = OverlayController()
        val blocking = VocaModal.BlockingNotice(
            title = "服务维护中",
            body = "请稍后再试",
            actionLabel = "重试",
            onAction = {},
        )
        controller.show(blocking)

        assertFalse(controller.requestDismiss())
        assertEquals(blocking, controller.activeModal.value)

        controller.show(VocaModal.Confirm(title = "普通确认", confirmLabel = "确定", onConfirm = {}))
        assertEquals(blocking, controller.activeModal.value)

        val updatedBlocking = VocaModal.BlockingNotice(title = "需要更新", body = "请升级客户端")
        controller.show(updatedBlocking)
        assertEquals(updatedBlocking, controller.activeModal.value)

        controller.dismiss()
        assertNull(controller.activeModal.value)
    }

    @Test
    fun `Document 弹窗默认可由用户收起且不受 updateBusy 影响`() {
        val controller = OverlayController()
        val agreement = VocaModal.Document(
            title = LegalContent.UserAgreementTitle,
            body = LegalContent.UserAgreementBody,
        )
        assertEquals("知道了", agreement.confirmLabel)
        assertTrue(OverlayController.isUserDismissible(agreement))
        assertTrue(LegalContent.UserAgreementBody.isNotBlank())
        assertTrue(LegalContent.PrivacyPolicyBody.isNotBlank())
        assertEquals("我已阅读并同意《用户协议》与《隐私政策》", LegalContent.ConsentCheckboxLabel)

        controller.show(agreement)
        assertEquals(agreement, controller.activeModal.value)

        // Document 不具备忙碌态，updateBusy 不改变弹窗内容或可收起性。
        controller.updateBusy(true)
        assertEquals(agreement, controller.activeModal.value)
        assertTrue(controller.requestDismiss())
        assertNull(controller.activeModal.value)
    }

    @Test
    fun `Feedback 弹窗在忙碌态锁定收起并在 updateBusy 复位后恢复`() {
        val controller = OverlayController()
        val submitted = mutableListOf<Triple<String, String, Boolean>>()
        val onSubmit: (String, String, Boolean) -> Unit = { message, contact, includeLog ->
            submitted += Triple(message, contact, includeLog)
        }
        val feedback = VocaModal.Feedback(onSubmit = onSubmit)
        assertFalse(feedback.busy)
        assertTrue(OverlayController.isUserDismissible(feedback))

        controller.show(feedback)
        assertEquals(feedback, controller.activeModal.value)

        controller.updateBusy(true)
        val busyFeedback = controller.activeModal.value as VocaModal.Feedback
        assertTrue(busyFeedback.busy)
        assertFalse(OverlayController.isUserDismissible(busyFeedback))
        assertFalse(controller.requestDismiss())
        assertEquals(busyFeedback, controller.activeModal.value)

        // 忙碌态切换保持同一提交回调实例，界面表单状态不会因 copy 丢失。
        controller.updateBusy(false)
        val idleFeedback = controller.activeModal.value as VocaModal.Feedback
        assertFalse(idleFeedback.busy)
        assertTrue(idleFeedback.onSubmit === onSubmit)
        assertTrue(OverlayController.isUserDismissible(idleFeedback))
        idleFeedback.onSubmit("录音正常", "a@b.com", true)
        assertEquals(listOf(Triple("录音正常", "a@b.com", true)), submitted)

        assertTrue(controller.requestDismiss())
        assertNull(controller.activeModal.value)

        // 初始即为忙碌态时同样拒绝用户收起，程序侧 dismiss 仍可直接关闭。
        controller.show(VocaModal.Feedback(busy = true, onSubmit = onSubmit))
        assertFalse(controller.requestDismiss())
        assertNotNull(controller.activeModal.value)
        controller.dismiss()
        assertNull(controller.activeModal.value)
    }

    @Test
    fun `BlockingNotice 优先级高于 Document 与忙碌态 Feedback`() {
        val controller = OverlayController()
        val document = VocaModal.Document(
            title = LegalContent.PrivacyPolicyTitle,
            body = LegalContent.PrivacyPolicyBody,
        )
        val busyFeedback = VocaModal.Feedback(busy = true) { _, _, _ -> }
        val blocking = VocaModal.BlockingNotice(
            title = "需要更新",
            body = "请升级至最新版本",
        )

        // 强阻断公告可抢占已展示的 Document 与忙碌态 Feedback。
        controller.show(document)
        controller.show(blocking)
        assertEquals(blocking, controller.activeModal.value)

        // 强阻断公告展示期间，Document 与 Feedback 均无法抢占。
        controller.show(document)
        assertEquals(blocking, controller.activeModal.value)
        controller.show(busyFeedback)
        assertEquals(blocking, controller.activeModal.value)

        controller.dismiss()
        controller.show(busyFeedback)
        controller.show(blocking)
        assertEquals(blocking, controller.activeModal.value)
        assertFalse(controller.requestDismiss())
    }

    @Test
    fun `VocaAnchorPositionProvider 优先置于锚点下方、越界自动上翻并收进左右边距`() {
        val window = IntSize(width = 360, height = 800)
        val popup = IntSize(width = 200, height = 150)

        // 显式坐标且下方空间充足：贴锚点下方右对齐。
        val belowProvider = VocaAnchorPositionProvider(
            anchorBottomPx = 200,
            anchorRightPx = 320,
            anchorTopPx = 156,
            gapPx = 8,
            edgeMarginPx = 12,
        )
        assertEquals(
            IntOffset(x = 120, y = 208),
            belowProvider.calculatePosition(IntRect.Zero, window, LayoutDirection.Ltr, popup),
        )

        // 锚点贴底下方放不下：自动翻到锚点上方。
        val flipProvider = VocaAnchorPositionProvider(
            anchorBottomPx = 740,
            anchorRightPx = 355,
            anchorTopPx = 696,
            gapPx = 8,
            edgeMarginPx = 12,
        )
        assertEquals(
            IntOffset(x = 148, y = 538),
            flipProvider.calculatePosition(IntRect.Zero, window, LayoutDirection.Ltr, popup),
        )

        // 锚点贴左侧时收进左边距，不溢出屏幕左沿。
        val leftClampProvider = VocaAnchorPositionProvider(
            anchorBottomPx = 100,
            anchorRightPx = 80,
            anchorTopPx = 56,
            gapPx = 4,
            edgeMarginPx = 16,
        )
        assertEquals(
            IntOffset(x = 16, y = 104),
            leftClampProvider.calculatePosition(IntRect.Zero, window, LayoutDirection.Ltr, popup),
        )

        // 省略显式锚点坐标时读取 anchorBounds，并兼容用于阴影内缩补偿的负 gapPx。
        val boundsProvider = VocaAnchorPositionProvider(gapPx = -16, edgeMarginPx = 8)
        val anchorBounds = IntRect(left = 20, top = 700, right = 340, bottom = 744)
        assertEquals(
            IntOffset(x = 140, y = 566),
            boundsProvider.calculatePosition(anchorBounds, window, LayoutDirection.Ltr, popup),
        )

        // 极窄窗口或超大浮层不抛异常。
        val tightOffset = boundsProvider.calculatePosition(
            anchorBounds = IntRect(0, 0, 100, 40),
            windowSize = IntSize(120, 100),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(200, 150),
        )
        assertEquals(IntOffset(0, 0), tightOffset)
    }
}
