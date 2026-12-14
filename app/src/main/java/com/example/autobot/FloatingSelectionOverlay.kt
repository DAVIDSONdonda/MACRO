package com.example.autobot

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.max

class FloatingSelectionOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {

    private var rootView: View? = null
    private var params: WindowManager.LayoutParams? = null

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        actionLabel: String,
        initialRect: RectZone? = null,
        onConfirm: (RectZone) -> Unit
    ) {
        dismiss()

        val metrics = context.resources.displayMetrics
        val boxWidth = initialRect?.width ?: (metrics.widthPixels / 2)
        val boxHeight = initialRect?.height ?: (metrics.heightPixels / 5)
        val startX = initialRect?.left ?: ((metrics.widthPixels - boxWidth) / 2)
        val startY = initialRect?.top ?: ((metrics.heightPixels - boxHeight) / 2)

        val layoutParams = WindowManager.LayoutParams(
            boxWidth,
            boxHeight,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        val frameView = object : View(context) {
            private val borderPaint = Paint().apply {
                color = Color.parseColor("#00E676")
                style = Paint.Style.STROKE
                strokeWidth = 6f
            }
            private val fillPaint = Paint().apply {
                color = Color.parseColor("#2200E676")
                style = Paint.Style.FILL
            }
            private val handlePaint = Paint().apply {
                color = Color.parseColor("#FF9100")
                style = Paint.Style.FILL
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), borderPaint)
                val handleSize = 48f
                canvas.drawRect(
                    width - handleSize,
                    height - handleSize,
                    width.toFloat(),
                    height.toFloat(),
                    handlePaint
                )
            }
        }

        val actionButton = Button(context).apply {
            text = actionLabel
            setBackgroundColor(Color.parseColor("#1E88E5"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val currentZone = RectZone(
                    left = max(0, layoutParams.x),
                    top = max(0, layoutParams.y),
                    width = max(40, layoutParams.width),
                    height = max(40, layoutParams.height)
                )
                dismiss()
                onConfirm(currentZone)
            }
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(actionButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(frameView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            ))
        }

        var initialTouchX = 0f
        var initialTouchY = 0f
        var initialPosX = 0
        var initialPosY = 0
        var initialW = 0
        var initialH = 0
        var isResizing = false

        frameView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    initialPosX = layoutParams.x
                    initialPosY = layoutParams.y
                    initialW = layoutParams.width
                    initialH = layoutParams.height

                    val handleThreshold = 60
                    isResizing = (event.x >= v.width - handleThreshold) &&
                        (event.y >= v.height - handleThreshold)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (isResizing) {
                        layoutParams.width = max(120, initialW + dx)
                        layoutParams.height = max(120, initialH + dy)
                    } else {
                        layoutParams.x = initialPosX + dx
                        layoutParams.y = initialPosY + dy
                    }
                    windowManager.updateViewLayout(container, layoutParams)
                    frameView.invalidate()
                    true
                }

                else -> false
            }
        }

        rootView = container
        params = layoutParams
        windowManager.addView(container, layoutParams)
    }

    fun dismiss() {
        rootView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        rootView = null
        params = null
    }
}
