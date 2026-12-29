package com.shilapi.xcertplay.connection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.shilapi.xcertplay.orchestration.progress.ConnectionOutcome
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgressSnapshot
import com.shilapi.xcertplay.orchestration.progress.ConnectionStep
import java.util.Locale

/** Seven-stage connection artwork. The host retains ownership of navigation and retry actions. */
internal class CpStageArt(
    context: Context,
    parent: FrameLayout,
    private val onBack: () -> Unit,
    private val onRetry: () -> Unit,
) {
    private val appContext = context
    private val handler = Handler(Looper.getMainLooper())
    private val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
    private val base = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
    private val layers = arrayOfNulls<ImageView>(8)
    private val bitmaps = arrayOfNulls<Bitmap>(8)
    private val caption = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 28f
        paint.isFakeBoldText = true
        text = LABELS[0]
    }
    private val elapsed = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(108, 124, 140))
        textSize = 20f
        text = "总耗时 0.0 秒"
        visibility = View.GONE
    }
    private val action = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(230, 214, 235))
        textSize = 20f
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        contentDescription = "返回"
        background = GradientDrawable().apply {
            setColor(Color.argb(64, 38, 128, 255))
            setStroke(dp(2), Color.argb(153, 102, 180, 255))
            cornerRadius = dp(60).toFloat()
        }
    }
    private val error = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(255, 123, 114))
        textSize = 16f
        visibility = View.GONE
    }

    private var model: ConnectionProgress? = null
    private var lastStage = -1
    private var targetStage = 0
    private var failed = false
    private var intro = true
    private var focused = false
    private var preDrawn = false
    private var introStartedAt = 0L
    private var nextStagePosted = false
    private var sixPosted = false
    private var tickerPosted = false
    private var autoAdvanceToSix = true

    private val advance = Runnable {
        nextStagePosted = false
        if (!intro && !failed && lastStage < targetStage) {
            setStage(lastStage + 1)
            scheduleAdvance()
        }
    }
    private val sixth = Runnable {
        sixPosted = false
        if (!intro && !failed && autoAdvanceToSix && lastStage == 5) {
            setStage(6)
            scheduleAdvance()
        }
    }
    private val introEnd = Runnable { endIntro() }
    private val introFallback = Runnable { startIntroNow() }
    private val ticker = object : Runnable {
        override fun run() {
            tickerPosted = false
            tick()
            scheduleTick()
        }
    }
    private val preDrawListener = object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (lit.viewTreeObserver.isAlive) lit.viewTreeObserver.removeOnPreDrawListener(this)
            preDrawn = true
            startIntroIfReady()
            return true
        }
    }
    private val lit: ImageView get() = layers[1]!!

    init {
        layers[1] = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
        root.addView(base, FrameLayout.LayoutParams(-1, -1))
        root.addView(lit, FrameLayout.LayoutParams(-1, -1))
        root.addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            // Match the original 1280x720 artwork's source-pixel coordinates.
            topMargin = 524
        })
        root.addView(elapsed, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 588
        })
        root.addView(action, FrameLayout.LayoutParams(dp(150), dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 624
        })
        root.addView(error, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 676
        })
        action.setOnClickListener { if (failed) onRetry() else onBack() }
        parent.addView(root, FrameLayout.LayoutParams(-1, -1))
        lit.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        setStage(0)
        handler.postDelayed(introFallback, INTRO_FALLBACK_MILLIS)
        scheduleTick()
    }

    fun onFocused(hasFocus: Boolean) {
        focused = hasFocus
        if (hasFocus) startIntroIfReady()
    }

    fun onRender(progress: ConnectionProgress?) {
        if (model !== progress) {
            model = progress
            root.removeCallbacks(advance)
            root.removeCallbacks(sixth)
            lastStage = -1
            targetStage = 0
            nextStagePosted = false
            sixPosted = false
            failed = false
            error.visibility = View.GONE
            action.text = "返回"
            action.contentDescription = "返回"
            if (!intro) setStage(0)
        }
        val snapshot = progress?.snapshot() ?: return
        autoAdvanceToSix = ConnectionStep.WIRELESS_BOOTSTRAP !in snapshot.steps
        elapsed.text = String.format(Locale.getDefault(), "总耗时 %.1f 秒", snapshot.overallMillis / 1000.0)
        caption.text = labelFor(snapshot)
        val stage = stageFor(snapshot)
        if (stage == FAILED_STAGE) {
            if (!intro) showFailure()
            return
        }
        if (failed) {
            failed = false
            error.visibility = View.GONE
            action.text = "返回"
            action.contentDescription = "返回"
        }
        if (intro) {
            if (stage > 0) targetStage = stage.coerceAtMost(7)
            return
        }
        if (stage < 0 || (progress.hasRendered && stage == 7)) {
            root.visibility = View.GONE
            return
        }
        root.visibility = View.VISIBLE
        if (stage <= 1) {
            targetStage = 0
            root.removeCallbacks(sixth)
            sixPosted = false
            if (lastStage != 0) setStage(0)
        } else {
            targetStage = stage.coerceAtMost(7)
            if (lastStage < 1) setStage(1)
            scheduleAdvance()
        }
    }

    fun dispose() {
        handler.removeCallbacksAndMessages(null)
        root.removeCallbacks(advance)
        root.removeCallbacks(sixth)
        if (lit.viewTreeObserver.isAlive) lit.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        (root.parent as? ViewGroup)?.removeView(root)
        root.removeAllViews()
        bitmaps.filterNotNull().distinct().forEach(Bitmap::recycle)
        bitmaps.fill(null)
    }

    private fun tick() {
        if (intro && introStartedAt != 0L && SystemClock.uptimeMillis() - introStartedAt >= INTRO_MILLIS) endIntro()
        model?.let(::onRender)
    }

    private fun scheduleTick() {
        if (!tickerPosted && root.parent != null) {
            tickerPosted = true
            handler.postDelayed(ticker, TICK_MILLIS)
        }
    }

    private fun scheduleAdvance() {
        if (!intro && !failed && lastStage == 5 && autoAdvanceToSix) {
            if (!sixPosted) {
                sixPosted = true
                root.postDelayed(sixth, SIXTH_MILLIS)
            }
            return
        }
        if (!nextStagePosted && !intro && !failed && lastStage < targetStage) {
            nextStagePosted = true
            root.postDelayed(advance, ADVANCE_MILLIS)
        }
    }

    private fun setStage(requested: Int) {
        val stage = requested.coerceIn(0, 7)
        if (stage == lastStage) return
        if (base.drawable == null) base.setImageBitmap(loadAsset("cp_stage_base.jpg"))
        for (index in 1..stage) {
            val layer = layers[index] ?: ImageView(appContext).also {
                it.scaleType = ImageView.ScaleType.FIT_XY
                // Insert each additional bitmap immediately below the caption, time and buttons.
                root.addView(it, root.indexOfChild(caption), FrameLayout.LayoutParams(-1, -1))
                layers[index] = it
            }
            val bitmap = bitmaps[index]
                ?: loadAsset("cp_stage_overlay_$index.webp")?.also { bitmaps[index] = it }
                ?: return
            layer.setImageBitmap(bitmap)
            layer.visibility = View.VISIBLE
        }
        for (index in (stage + 1)..7) layers[index]?.visibility = View.GONE
        lastStage = stage
        root.visibility = View.VISIBLE
    }

    private fun showFailure() {
        failed = true
        action.text = "重试"
        action.contentDescription = "重试连接"
        error.text = "连接失败：${caption.text}"
        error.visibility = View.VISIBLE
        root.visibility = View.VISIBLE
        if (lastStage < 1) setStage(1)
        targetStage = lastStage
    }

    private fun startIntroIfReady() {
        if (intro && focused && preDrawn) startIntroNow()
    }

    private fun startIntroNow() {
        if (intro && introStartedAt == 0L) {
            introStartedAt = SystemClock.uptimeMillis()
            handler.postDelayed(introEnd, INTRO_MILLIS)
        }
    }

    private fun endIntro() {
        if (!intro) return
        intro = false
        introStartedAt = 0L
        elapsed.visibility = View.VISIBLE
        action.visibility = View.VISIBLE
        setStage(0)
        scheduleAdvance()
    }

    private fun loadAsset(name: String): Bitmap? = runCatching {
        appContext.assets.open(name).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density + 0.5f).toInt()

    private fun stageFor(snapshot: ConnectionProgressSnapshot): Int {
        if (snapshot.outcome == ConnectionOutcome.RETRYING) return 1
        if (snapshot.outcome == ConnectionOutcome.FAILED || snapshot.failure != null) return FAILED_STAGE
        if (snapshot.outcome == ConnectionOutcome.COMPLETE) return 7
        if (snapshot.outcome == ConnectionOutcome.CANCELLED && snapshot.attempt > 0) return -1

        val networkIndex = snapshot.steps.indexOf(ConnectionStep.NETWORK)
        val deviceIndex = snapshot.steps.indexOf(ConnectionStep.DEVICE)
        val wirelessOrder = networkIndex >= 0 && deviceIndex >= 0 && networkIndex < deviceIndex
        val pioneerWireless = ConnectionStep.WIRELESS_BOOTSTRAP in snapshot.steps

        // The wireless models reach NETWORK before DEVICE. The artwork only advances, so map
        // those model orders to a matching monotonic light sequence; captions remain model-based.
        return when (snapshot.current) {
            ConnectionStep.PREPARATION, ConnectionStep.PERMISSIONS -> 1
            ConnectionStep.NETWORK -> if (wirelessOrder) 2 else 4
            ConnectionStep.DEVICE -> if (wirelessOrder) 3 else 2
            ConnectionStep.CONTROL -> if (wirelessOrder) 4 else 3
            ConnectionStep.CHANNEL -> 4
            ConnectionStep.WIRELESS_BOOTSTRAP -> if (pioneerWireless) 5 else 4
            ConnectionStep.WIRELESS_JOIN -> if (pioneerWireless) 5 else 4
            ConnectionStep.SESSION -> if (pioneerWireless) 6 else 5
            ConnectionStep.VIDEO -> 7
        }
    }

    private fun labelFor(snapshot: ConnectionProgressSnapshot): String = when {
        snapshot.outcome == ConnectionOutcome.RETRYING -> LABELS[1]
        snapshot.outcome == ConnectionOutcome.COMPLETE -> LABELS[7]
        snapshot.current == ConnectionStep.DEVICE -> LABELS[2]
        snapshot.current == ConnectionStep.CONTROL -> LABELS[3]
        snapshot.current == ConnectionStep.NETWORK ||
            snapshot.current == ConnectionStep.WIRELESS_BOOTSTRAP ||
            snapshot.current == ConnectionStep.WIRELESS_JOIN ||
            snapshot.current == ConnectionStep.CHANNEL -> LABELS[4]
        snapshot.current == ConnectionStep.SESSION -> LABELS[5]
        snapshot.current == ConnectionStep.VIDEO -> LABELS[7]
        else -> LABELS[1]
    }

    private companion object {
        const val FAILED_STAGE = -2
        const val TICK_MILLIS = 500L
        const val ADVANCE_MILLIS = 200L
        const val SIXTH_MILLIS = 450L
        const val INTRO_MILLIS = 280L
        const val INTRO_FALLBACK_MILLIS = 700L
        val LABELS = listOf("准备连接", "准备连接", "连接蓝牙", "连接iPhone", "连接网络", "配对与认证", "显示Carplay", "完成点亮")
    }
}
