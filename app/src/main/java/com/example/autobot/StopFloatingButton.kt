package com.example.autobot

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button

class StopFloatingButton(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var stopButton: Button? = null

    fun show(onStopClicked: () -> Unit) {
        hide()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 120
        }

        val btn = Button(context).apply {
            text = "STOP"
            setBackgroundColor(Color.parseColor("#E53935"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                hide()
                onStopClicked()
            }
        }

        stopButton = btn
        windowManager.addView(btn, params)
    }

    fun hide() {
        stopButton?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        stopButton = null
    }
}
