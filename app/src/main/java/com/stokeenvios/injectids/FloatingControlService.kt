package com.stokeenvios.injectids

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import kotlin.math.abs

class FloatingControlService : Service() {

    companion object {
        private var activeInstance: FloatingControlService? = null

        fun stopOverlay(context: Context) {
            activeInstance?.removeOverlayNow()
            context.stopService(Intent(context, FloatingControlService::class.java))
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var store: LoopStateStore
    private var floatingView: View? = null
    private var btnAction: Button? = null
    private var lastToggleAt = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            updateButtonLabel()
            mainHandler.postDelayed(this, 500L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        store = LoopStateStore(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createFloatingButton()
        mainHandler.post(refreshRunnable)
    }

    private fun createFloatingButton() {
        if (floatingView != null) return

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 36
            y = 880
        }

        val button = Button(this).apply {
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(28, 18, 28, 18)
            elevation = 8f
            background = GradientDrawable().apply {
                cornerRadius = 50f
                setColor(Color.parseColor("#3483FA"))
                setStroke(3, Color.parseColor("#FFE600"))
            }
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        button.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        moved = true
                        params.x = (initialX + dx).coerceAtLeast(0)
                        params.y = (initialY + dy).coerceAtLeast(0)
                        windowManager.updateViewLayout(v, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }

        button.setOnClickListener {
            toggleLoopExecution()
        }

        btnAction = button
        floatingView = button

        updateButtonLabel()
        windowManager.addView(button, params)
    }

    private fun toggleLoopExecution() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleAt < 400L) return
        lastToggleAt = now

        val queue = store.getQueue()
        if (queue.isEmpty()) {
            store.appendLog("Botão flutuante: fila vazia. Selecione um driver com IDs.")
            updateButtonLabel()
            return
        }

        if (!store.isRunning) {
            if (store.currentIndex >= queue.size) {
                store.currentIndex = 0
            }
            store.isRunning = true
            store.appendLog("Botão flutuante iniciou loop para '${store.selectedDriver}' (${store.currentIndex}/${queue.size}).")
        } else {
            store.isRunning = false
            store.appendLog("Botão flutuante pausou loop em ${store.currentIndex}/${queue.size}.")
        }
        updateButtonLabel()
    }

    private fun updateButtonLabel() {
        val btn = btnAction ?: return
        val driver = store.selectedDriver.ifBlank { "Sem Driver" }
        val total = store.getQueue().size
        val idx = store.currentIndex.coerceAtMost(total)
        val lastId = store.lastInsertedId.takeIf { it.isNotBlank() }?.let { " | Últ: $it" } ?: ""

        val bg = btn.background as? GradientDrawable
        if (store.isRunning) {
            btn.text = "⏸ $driver ($idx/$total)$lastId"
            bg?.setColor(Color.parseColor("#00A650"))
            bg?.setStroke(3, Color.parseColor("#FFFFFF"))
        } else {
            btn.text = "▶ $driver ($idx/$total)$lastId"
            bg?.setColor(Color.parseColor("#3483FA"))
            bg?.setStroke(3, Color.parseColor("#FFE600"))
        }
    }

    fun removeOverlayNow() {
        mainHandler.post {
            mainHandler.removeCallbacks(refreshRunnable)
            floatingView?.let { view ->
                try {
                    windowManager.removeViewImmediate(view)
                } catch (_: Exception) {
                    try {
                        windowManager.removeView(view)
                    } catch (_: Exception) {
                    }
                }
                floatingView = null
                btnAction = null
            }
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        removeOverlayNow()
        super.onDestroy()
    }
}
