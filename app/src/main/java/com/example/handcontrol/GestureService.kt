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

    // Vuốt dài & nhanh sang video mới ở dưới
    fun swipeUpLong() {
        if (isDragging || isStrokeInFlight) return
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.88f)
            lineTo(w * 0.5f, h * 0.10f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 180))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Vuốt dài & nhanh về video trước ở trên
    fun swipeDownLong() {
        if (isDragging || isStrokeInFlight) return
        val w = screenW()
        val h = screenH()
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.12f)
            lineTo(w * 0.5f, h * 0.90f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 180))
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

    // Kéo theo tay với độ nhạy cao (5.5x)
    fun updateDrag(handDeltaY: Float) {
        handler.post {
            if (!isDragging) return@post
            val h = screenH()
            val sensitivity = 5.5f
            val rawY = startY + (handDeltaY * h * sensitivity)
            targetY = rawY.coerceIn(h * 0.05f, h * 0.95f)
        }
    }

    // Thả tay: tự hất mạnh qua video mới hoặc chạm nhanh Play/Pause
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

            // Chỉ cần đã kéo quá 5% màn hình -> tự hất mạnh sát mép để chắc chắn qua video
            val finalY = if (absDragged > h * 0.05f) {
                if (totalDragged < 0f) h * 0.04f else h * 0.96f
            } else {
                currentY
            }

            if (abs(finalY - currentY) > 1f) {
                path.lineTo(dragX, finalY)
            }
            val releaseDuration = if (abs(finalY - currentY) > 1f) 80L else 20L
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
            val nextStroke = prevStroke.continueStroke(path, 0, 40L, true)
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
