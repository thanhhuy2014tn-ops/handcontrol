package com.example.handcontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs

class GestureService : AccessibilityService() {
    companion object {
        var instance: GestureService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var isDragging = false
    private var isStrokeInFlight = false
    private var pendingRelease = false

    private var dragX = 540f
    private var startY = 1100f
    private var currentY = 1100f
    private var targetY = 1100f
    private var lastVelocityY = 0f

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        resetDragState()
    }

    override fun onDestroy() {
        super.onDestroy()
        resetDragState()
        instance = null
    }

    private fun screenW(): Float = resources.displayMetrics.widthPixels.toFloat()
    private fun screenH(): Float = resources.displayMetrics.heightPixels.toFloat()

    private fun resetDragState() {
        isDragging = false
        isStrokeInFlight = false
        pendingRelease = false
        activeStroke = null
    }

    // Vuốt dài sang video mới ở dưới (kéo màn hình lên)
    fun swipeUpLong() {
        if (isDragging || isStrokeInFlight) return
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.82f)
            lineTo(w * 0.5f, h * 0.16f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 220))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Vuốt dài về video trước ở trên (kéo màn hình xuống)
    fun swipeDownLong() {
        if (isDragging || isStrokeInFlight) return
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.18f)
            lineTo(w * 0.5f, h * 0.84f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 220))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Bắt đầu chạm giữ khi chụm 2 đầu ngón tay
    fun beginDrag() {
        handler.post {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@post
            if (isDragging || isStrokeInFlight) return@post

            val w = screenW()
            val h = screenH()
            dragX = w * 0.5f
            startY = h * 0.5f
            currentY = startY
            targetY = startY
            lastVelocityY = 0f
            pendingRelease = false
            isDragging = true
            isStrokeInFlight = true

            val path = Path().apply { moveTo(dragX, currentY) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 30L, true)
            activeStroke = stroke

            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                gestureCallback,
                handler
            )
            if (!dispatched) resetDragState()
        }
    }

    // Cập nhật vị trí kéo theo tay (handDeltaY < 0: tay đưa lên -> kéo màn hình lên)
    fun updateDrag(handDeltaY: Float) {
        handler.post {
            if (!isDragging) return@post
            val h = screenH()
            val sensitivity = 3.5f
            val rawY = startY + (handDeltaY * h * sensitivity)
            val clamped = rawY.coerceIn(h * 0.06f, h * 0.94f)
            lastVelocityY = clamped - targetY
            targetY = clamped
        }
    }

    // Thả tay: kết thúc kéo (có quán tính) hoặc chạm nhanh Play/Pause
    fun endDrag() {
        handler.post {
            if (!isDragging) return@post
            pendingRelease = true
            if (!isStrokeInFlight) {
                dispatchContinueOrRelease()
            }
        }
    }

    private val gestureCallback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            isStrokeInFlight = false
            if (isDragging) {
                dispatchContinueOrRelease()
            }
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            resetDragState()
        }
    }

    private fun dispatchContinueOrRelease() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            resetDragState()
            return
        }
        val prevStroke = activeStroke ?: run {
            resetDragState()
            return
        }

        val h = screenH()
        val path = Path().apply { moveTo(dragX, currentY) }

        if (pendingRelease) {
            val totalDragged = currentY - startY
            val absDragged = abs(totalDragged)

            // Thêm quán tính nếu đã kéo một đoạn để video chuyển dứt khoát
            val finalY = if (absDragged > h * 0.08f && totalDragged * lastVelocityY >= 0f) {
                val push = if (totalDragged < 0f) -h * 0.25f else h * 0.25f
                (currentY + push).coerceIn(h * 0.05f, h * 0.95f)
            } else {
                currentY
            }

            if (finalY != currentY) {
                path.lineTo(dragX, finalY)
            }
            val releaseDuration = if (finalY != currentY) 90L else 20L
            val endStroke = prevStroke.continueStroke(path, 0, releaseDuration, false)

            isDragging = false
            pendingRelease = false
            activeStroke = null
            isStrokeInFlight = true

            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(endStroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        isStrokeInFlight = false
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        isStrokeInFlight = false
                    }
                },
                handler
            )
            if (!dispatched) isStrokeInFlight = false
        } else {
            val nextY = targetY
            if (abs(nextY - currentY) > 1f) {
                path.lineTo(dragX, nextY)
            }
            currentY = nextY
            val nextStroke = prevStroke.continueStroke(path, 0, 45L, true)
            activeStroke = nextStroke
            isStrokeInFlight = true
            val dispatched = dispatchGesture(
                GestureDescription.Builder().addStroke(nextStroke).build(),
                gestureCallback,
                handler
            )
            if (!dispatched) resetDragState()
        }
    }
}
