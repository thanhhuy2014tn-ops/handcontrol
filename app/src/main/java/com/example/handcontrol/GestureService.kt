package com.example.handcontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class GestureService : AccessibilityService() {
    companion object {
        var instance: GestureService? = null
    }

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

    // Hất nhanh & dài (110ms) để chắc chắn qua video mới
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

    // Hất nhanh & dài về video trước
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

    // Chạm tại tọa độ bất kỳ
    fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Chạm giữa màn hình (Play / Pause)
    fun tapCenter() {
        tapAt(screenW() * 0.5f, screenH() * 0.5f)
    }

    // Tự tìm và bấm bất kỳ nút/chữ nào trên màn hình
    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = query.trim().lowercase()
        if (target.isEmpty()) return false

        val matchedNode = findNodeByText(root, target) ?: return false

        // Cách 1: Thử bấm trực tiếp hoặc bấm vào khung cha của nút đó
        var clickable: AccessibilityNodeInfo? = matchedNode
        while (clickable != null) {
            if (clickable.isClickable) {
                if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            clickable = clickable.parent
        }

        // Cách 2: Nếu nút bị khóa ACTION_CLICK -> lấy tọa độ tâm nút rồi chạm tay ảo
        val rect = Rect()
        matchedNode.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            tapAt(rect.exactCenterX(), rect.exactCenterY())
            return true
        }
        return false
    }

    private fun findNodeByText(node: AccessibilityNodeInfo?, target: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""

        if (text.contains(target) || desc.contains(target)) {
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
