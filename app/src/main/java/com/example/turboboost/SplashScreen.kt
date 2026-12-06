package com.example.turboboost

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class SplashScreen(context: Context) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private var dotCount = 0
    private var finished = false
    private val dots: TextView = TextView(context).apply {
        text = "."
        setTextColor(Color.WHITE)
        textSize = 24f
        gravity = Gravity.CENTER
        setPadding(0, 28, 0, 0)
    }

    private val dotRunnable = object : Runnable {
        override fun run() {
            if (finished) return
            dotCount = (dotCount + 1) % 4
            dots.text = ".".repeat(dotCount)
            handler.postDelayed(this, 250L)
        }
    }

    init {
        setBackgroundColor(Color.parseColor("#05070A"))
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val title = TextView(context).apply {
            text = "TurboBoost"
            setTextColor(Color.WHITE)
            textSize = 34f
            gravity = Gravity.CENTER
            letterSpacing = 0.05f
            setShadowLayer(16f, 0f, 0f, Color.parseColor("#88F2580A"))
        }
        box.addView(title)

        val sub = TextView(context).apply {
            text = "Запуск оптимизатора..."
            setTextColor(Color.parseColor("#AAFFFFFF"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 0)
        }
        box.addView(sub)

        box.addView(dots)
        handler.post(dotRunnable)
    }

    fun start(onDone: () -> Unit) {
        handler.postDelayed({
            if (finished) return@postDelayed
            finished = true
            handler.removeCallbacks(dotRunnable)
            onDone()
        }, 450L)
    }

    override fun onDetachedFromWindow() {
        finished = true
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}
