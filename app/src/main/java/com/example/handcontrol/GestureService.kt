package com.example.handcontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

data class ScreenElement(val id: Int, val label: String, val rect: Rect)

class GestureService : AccessibilityService() {
    companion object {
        var instance: GestureService? = null
    }

    @Volatile
    private var lastElements: List<ScreenElement> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    private fun screenW(): Float = resources.displayMetrics.widthPixels.toFloat()
    private fun screenH(): Float = resources.displayMetrics.heightPixels.toFloat()

    fun swipeNext() {
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.88f)
            lineTo(w * 0.5f, h * 0.10f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 110))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun swipePrev() {
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.12f)
            lineTo(w * 0.5f, h * 0.90f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 110))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun tapCenter() {
        tapAt(screenW() * 0.5f, screenH() * 0.5f)
    }

    // Quét tối đa 90 nút trên màn hình (lọc bỏ trùng lặp để thấy hết danh sách tin nhắn)
    fun scanScreenElements(): String {
        val root = rootInActiveWindow ?: return ""
        val list = mutableListOf<ScreenElement>()
        val seen = mutableSetOf<String>()
        collectElements(root, list, seen)
        lastElements = list

        if (list.isEmpty()) return ""
        return list.joinToString(" | ") { "[${it.id}] ${it.label}" }
    }

    private fun collectElements(
        node: AccessibilityNodeInfo?,
        list: MutableList<ScreenElement>,
        seen: MutableSet<String>
    ) {
        if (node == null || list.size >= 90) return

        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim() ?: ""
        } else ""

        val label = when {
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            hint.isNotEmpty() -> hint
            else -> ""
        }

        if (label.isNotEmpty()) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty && rect.width() > 10 && rect.height() > 10) {
                val cleanLabel = label.replace("\n", " ").take(32)
                val key = "$cleanLabel@${rect.centerX() / 30}_${rect.centerY() / 30}"
                if (seen.add(key)) {
                    list.add(ScreenElement(list.size + 1, cleanLabel, rect))
                }
            }
        }

        for (i in 0 until node.childCount) {
            collectElements(node.getChild(i), list, seen)
        }
    }

    fun clickById(id: Int): Boolean {
        val item = lastElements.firstOrNull { it.id == id } ?: return false
        tapAt(item.rect.exactCenterX(), item.rect.exactCenterY())
        return true
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var clickable: AccessibilityNodeInfo? = node
        while (clickable != null) {
            if (clickable.isClickable) {
                if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            clickable = clickable.parent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            tapAt(rect.exactCenterX(), rect.exactCenterY())
            return true
        }
        return false
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = query.trim().lowercase()
        if (target.isEmpty()) return false

        val matchedNode = findNodeByText(root, target) ?: return false
        return clickNode(matchedNode)
    }

    fun focusInputBox(): Boolean {
        val root = rootInActiveWindow ?: return false
        val editable = findEditableNode(root) ?: return false
        editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return clickNode(editable)
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditableNode(root)
            ?: return false

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    // Bấm phím Enter / Tìm kiếm trên bàn phím ảo
    fun pressEnter(): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditableNode(root)
        if (target != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }
        // Dự phòng: chạm vào góc dưới bên phải bàn phím (vị trí nút Tìm kiếm / Enter)
        tapAt(screenW() * 0.91f, screenH() * 0.93f)
        return true
    }

    fun clearText(): Boolean = typeText("")

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByText(node: AccessibilityNodeInfo?, target: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.lowercase() ?: ""
        } else ""

        if (text.contains(target) || desc.contains(target) || hint.contains(target)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByText(node.getChild(i), target)
            if (found != null) return found
        }
        return null
    }

    fun goHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun goBack() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }
}
