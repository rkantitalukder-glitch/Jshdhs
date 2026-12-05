package com.example.ui.screens

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.automation.TabThreadPool
import com.example.automation.ViewportConfig
import com.example.automation.WebViewLifecycleManager
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.TelegramChannelConfig
import com.example.ui.components.FrostedGlassCard
import com.example.ui.components.GlobalStatsDashboardCard
import com.example.ui.components.NexusGradientActionButton
import com.example.ui.components.NexusTopHeader
import com.example.ui.components.TopTelegramChannelBar
import com.example.ui.components.TypewriterLogLine
import com.example.ui.components.bouncePressScale
import com.example.ui.theme.AmberBright
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberSecondary
import com.example.ui.theme.AppIcons
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.CyanBright
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanTertiary
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.ElectricVioletSoft
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorderBrush
import com.example.ui.theme.GlassSubtleBorderBrush
import com.example.ui.theme.InterFontFamily
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.MidnightOutline
import com.example.ui.theme.MidnightSurface
import com.example.ui.theme.MidnightSurfaceElevated
import com.example.ui.theme.MutedNebula
import com.example.ui.theme.SoftWhite
import com.example.ui.theme.SpaceDeepNavy
import com.example.ui.theme.SpaceGlassDark
import com.example.ui.theme.SpaceGlassElevated
import com.example.ui.theme.SpacePureBlack
import com.example.ui.theme.SunsetOrange
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletPrimary
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Context.dpPx(dp: Float): Int =
    (dp * resources.displayMetrics.density).roundToInt()

private fun countryFlagEmoji(countryCode: String): String {
    val clean = countryCode.trim().uppercase()
    if (clean.length != 2 || !clean[0].isLetter() || !clean[1].isLetter()) return "🌐"
    val first = Character.toChars(0x1F1E6 + (clean[0] - 'A'))
    val second = Character.toChars(0x1F1E6 + (clean[1] - 'A'))
    return String(first) + String(second)
}

/**
 * Lightweight native Deep Space Shimmer skeleton overlay shown only while a WebView pane
 * is idle/blank (`visibility = View.GONE` as soon as automation or page navigation begins).
 */
private class ShimmerPlaceholderView(
    context: Context,
    private val tabIndex: Int,
    private val accentColor: Int
) : View(context) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#0A0B10")
    }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#9AA3BC")
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#64748B")
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, resources.displayMetrics)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        alpha = 180
    }
    private val rect = RectF()
    private val gradientMatrix = Matrix()
    private var shimmerShader: LinearGradient? = null
    private var shimmerOffset = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1450L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            shimmerOffset = anim.animatedValue as Float
            if (visibility == VISIBLE && isAttachedToWindow) {
                invalidate()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            val base = AndroidColor.parseColor("#141726")
            val highlight = AndroidColor.argb(
                90,
                AndroidColor.red(accentColor),
                AndroidColor.green(accentColor),
                AndroidColor.blue(accentColor)
            )
            shimmerShader = LinearGradient(
                0f, 0f, w * 0.7f, h * 0.35f,
                intArrayOf(base, highlight, base),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            cardPaint.shader = shimmerShader
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimator()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimator()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private fun syncAnimator() {
        if (visibility == VISIBLE && isAttachedToWindow) {
            if (!animator.isStarted) animator.start()
        } else {
            if (animator.isStarted) animator.cancel()
        }
    }

    override fun onDraw(canvas: AndroidCanvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val pad = context.dpPx(12f).toFloat()
        val r = context.dpPx(12f).toFloat()
        val shader = shimmerShader
        if (shader != null) {
            val shiftX = (-w * 0.6f) + shimmerOffset * (w * 1.8f)
            gradientMatrix.setTranslate(shiftX, 0f)
            shader.setLocalMatrix(gradientMatrix)
        }

        // Top skeleton bar + status dot
        val barH1 = context.dpPx(10f).toFloat()
        rect.set(pad, pad, (w * 0.45f).coerceAtLeast(pad + 24f), pad + barH1)
        canvas.drawRoundRect(rect, r, r, cardPaint)
        canvas.drawCircle(w - pad - context.dpPx(5f), pad + barH1 / 2f, context.dpPx(4f).toFloat(), dotPaint)

        // Hero skeleton block
        val top2 = pad + barH1 + context.dpPx(10f)
        val heroH = (h * 0.34f).coerceIn(context.dpPx(28f).toFloat(), context.dpPx(64f).toFloat())
        if (top2 + heroH < h - pad) {
            rect.set(pad, top2, w - pad, top2 + heroH)
            canvas.drawRoundRect(rect, r, r, cardPaint)
        }

        // Secondary skeleton bar
        val top3 = top2 + heroH + context.dpPx(8f)
        val barH2 = context.dpPx(12f).toFloat()
        if (top3 + barH2 < h - pad - context.dpPx(26f)) {
            rect.set(pad, top3, (w * 0.72f).coerceAtLeast(pad + 32f), top3 + barH2)
            canvas.drawRoundRect(rect, r, r, cardPaint)
        }

        // Standby label anchored neatly at bottom
        val labelY = (h - pad - context.dpPx(14f)).coerceAtLeast(pad + barH1 + context.dpPx(14f))
        canvas.drawText("Engine T${tabIndex + 1} Standby", pad, labelY, textPaint)
        if (h > context.dpPx(110f)) {
            canvas.drawText("Tap Start Automation", pad, labelY + context.dpPx(12f), subTextPaint)
        }
    }
}

private class TabWebContainer(
    context: Context,
    val tabIndex: Int
) : LinearLayout(context) {
    var allowUserTouch: Boolean = true
    var onSelectPane: (() -> Unit)? = null
    var onToggleRunPane: (() -> Unit)? = null
    var onWipePane: (() -> Unit)? = null
    var onToggleFocusPane: (() -> Unit)? = null

    val webSlot: FrameLayout
    private val shimmerOverlay: ShimmerPlaceholderView
    private val statusDot: View
    private val statusGlow: View
    private val badgePill: TextView
    private val titleView: TextView
    private val countPill: TextView
    private val toggleBtn: TextView
    private val wipeBtn: TextView
    private val focusBtn: TextView
    private val borderDrawable: GradientDrawable

    private var lastStepText: String? = null
    private var lastCompletedCount: Int = -1
    private var lastIsRunning: Boolean? = null
    private var lastHasError: Boolean? = null
    private var lastIsSelected: Boolean? = null
    private var lastIsSplitView: Boolean? = null
    private var lastUrlBlank: Boolean? = null
    private var lastSyncedSw: Int = -1
    private var lastSyncedSh: Int = -1
    private var lastSyncedHostW: Int = -1
    private var lastSyncedSplit: Boolean? = null
    private var lastSyncedWebViewRef: java.lang.ref.WeakReference<WebView>? = null
    var hostWidthPx: Int = 0
    private val pendingScaleSync = Runnable { syncWebViewScale() }

    private val accentColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#8A2BE2") // Electric Violet
        1 -> AndroidColor.parseColor("#22D3EE") // Quantum Cyan
        2 -> AndroidColor.parseColor("#FF7F50") // Sunset Orange
        else -> AndroidColor.parseColor("#10B981") // Emerald
    }
    private val accentFillColor: Int = when (tabIndex) {
        0 -> AndroidColor.parseColor("#2A1647")
        1 -> AndroidColor.parseColor("#103242")
        2 -> AndroidColor.parseColor("#3D1E14")
        else -> AndroidColor.parseColor("#143B2E")
    }

    init {
        orientation = VERTICAL
        clipToOutline = true
        clipChildren = true
        clipToPadding = true
        val padPx = context.dpPx(1.5f)
        setPadding(padPx, padPx, padPx, padPx)

        borderDrawable = GradientDrawable().apply {
            setColor(AndroidColor.parseColor("#0A0B10"))
            cornerRadius = context.dpPx(18f).toFloat()
            setStroke(context.dpPx(1.25f), AndroidColor.parseColor("#25283D"))
        }
        background = borderDrawable

        val headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(AndroidColor.parseColor("#111320"))
            setPadding(context.dpPx(6f), context.dpPx(3f), context.dpPx(5f), context.dpPx(3f))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(31f))
            setOnClickListener { onSelectPane?.invoke() }
        }

        // Top-left Glass Badge (T1..T4)
        badgePill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(AndroidColor.parseColor("#F5F5F5"))
            setPadding(context.dpPx(5.5f), context.dpPx(1.5f), context.dpPx(5.5f), context.dpPx(1.5f))
            background = GradientDrawable().apply {
                setColor(accentFillColor)
                setStroke(context.dpPx(1f), colorMix(accentColor, 0.65f))
                cornerRadius = context.dpPx(8f).toFloat()
            }
            text = "T${tabIndex + 1}"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = context.dpPx(4f)
            }
        }

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT
            setTextColor(AndroidColor.parseColor("#B8C0D6"))
            isSingleLine = true
            maxLines = 1
            includeFontPadding = false
            minWidth = 0
            ellipsize = TextUtils.TruncateAt.END
            text = "Standby"
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dpPx(2f)
            }
        }

        countPill = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(AndroidColor.parseColor("#F5F5F5"))
            setPadding(context.dpPx(4f), context.dpPx(1f), context.dpPx(4f), context.dpPx(1f))
            background = GradientDrawable().apply {
                setColor(accentFillColor)
                cornerRadius = context.dpPx(6f).toFloat()
            }
            text = "0"
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = context.dpPx(2.5f)
            }
        }

        toggleBtn = createActionChip(context, "Run", accentFillColor, AndroidColor.parseColor("#F5F5F5")) {
            onSelectPane?.invoke()
            onToggleRunPane?.invoke()
        }
        wipeBtn = createActionChip(
            context,
            "Wipe",
            AndroidColor.parseColor("#181C2E"),
            AndroidColor.parseColor("#CBD5E1")
        ) {
            onSelectPane?.invoke()
            onWipePane?.invoke()
        }
        focusBtn = createActionChip(
            context,
            "Zoom",
            AndroidColor.parseColor("#181C2E"),
            AndroidColor.parseColor("#CBD5E1")
        ) {
            onSelectPane?.invoke()
            onToggleFocusPane?.invoke()
        }

        // Top-right Glowing Colored Status Dot
        val dotContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(context.dpPx(14f), context.dpPx(14f)).apply {
                marginStart = context.dpPx(3f)
            }
        }
        statusGlow = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AndroidColor.argb(60, 100, 116, 139))
            }
            layoutParams = FrameLayout.LayoutParams(context.dpPx(13f), context.dpPx(13f), Gravity.CENTER)
        }
        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AndroidColor.parseColor("#64748B"))
            }
            layoutParams = FrameLayout.LayoutParams(context.dpPx(7f), context.dpPx(7f), Gravity.CENTER)
        }
        dotContainer.addView(statusGlow)
        dotContainer.addView(statusDot)

        headerBar.addView(badgePill)
        headerBar.addView(titleView)
        headerBar.addView(countPill)
        headerBar.addView(toggleBtn)
        headerBar.addView(wipeBtn)
        headerBar.addView(focusBtn)
        headerBar.addView(dotContainer)

        val divider = View(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#1D2033"))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpPx(1f))
        }

        shimmerOverlay = ShimmerPlaceholderView(context, tabIndex, accentColor).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = VISIBLE
        }

        webSlot = FrameLayout(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#0A0B10"))
            clipToOutline = false
            clipChildren = true
            clipToPadding = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(shimmerOverlay)
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (abs(newW - oldW) > 4 || abs(newH - oldH) > 4) {
                    removeCallbacks(pendingScaleSync)
                    post(pendingScaleSync)
                }
            }
        }

        addView(headerBar)
        addView(divider)
        addView(webSlot)
    }

    var splitScaleActive: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                lastSyncedSplit = null
                syncWebViewScale()
            }
        }

    fun syncWebViewScale(force: Boolean = false) {
        val wv = (0 until webSlot.childCount).firstNotNullOfOrNull { webSlot.getChildAt(it) as? WebView } ?: return
        if (WebViewLifecycleManager.isDestroyed(wv)) return
        val sw = webSlot.width
        val sh = webSlot.height
        if (sw <= 0 || sh <= 0) return
        val effectiveHostW = if (hostWidthPx > 0) hostWidthPx else (parent as? View)?.width ?: 0
        val sameWebView = lastSyncedWebViewRef?.get() === wv
        if (!force &&
            sameWebView &&
            lastSyncedSplit == splitScaleActive &&
            abs(sw - lastSyncedSw) <= 4 &&
            abs(sh - lastSyncedSh) <= 4 &&
            abs(effectiveHostW - lastSyncedHostW) <= 4
        ) {
            return
        }
        lastSyncedWebViewRef = java.lang.ref.WeakReference(wv)
        lastSyncedSw = sw
        lastSyncedSh = sh
        lastSyncedHostW = effectiveHostW
        lastSyncedSplit = splitScaleActive

        val metrics = ViewportConfig.computePaneViewportMetrics(
            slotWidthPx = sw,
            slotHeightPx = sh,
            density = resources.displayMetrics.density,
            hostWidthPx = effectiveHostW,
            isSplitView = splitScaleActive
        )

        var changed = false
        val lp = (wv.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(metrics.targetWidthPx, metrics.targetHeightPx, Gravity.TOP or Gravity.START).also {
                changed = true
            }
        if (lp.width != metrics.targetWidthPx || lp.height != metrics.targetHeightPx || lp.gravity != (Gravity.TOP or Gravity.START)) {
            lp.width = metrics.targetWidthPx
            lp.height = metrics.targetHeightPx
            lp.gravity = Gravity.TOP or Gravity.START
            wv.layoutParams = lp
            changed = true
        }
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        if (wv.pivotX != 0f) { wv.pivotX = 0f; changed = true }
        if (wv.pivotY != 0f) { wv.pivotY = 0f; changed = true }
        if (abs(wv.scaleX - metrics.scale) > 0.001f) { wv.scaleX = metrics.scale; changed = true }
        if (abs(wv.scaleY - metrics.scale) > 0.001f) { wv.scaleY = metrics.scale; changed = true }
        if (changed) {
            wv.requestLayout()
        }
    }

    private fun createActionChip(
        context: Context,
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isSingleLine = true
        maxLines = 1
        includeFontPadding = false
        ellipsize = null
        setTextColor(fgColor)
        setPadding(context.dpPx(4.5f), context.dpPx(2f), context.dpPx(4.5f), context.dpPx(2f))
        minWidth = 0
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = context.dpPx(6f).toFloat()
        }
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = context.dpPx(2f)
        }
        setOnClickListener { onClick() }
    }

    fun bindState(
        tab: RunnerTabUiState,
        isSelected: Boolean,
        isSplitView: Boolean
    ) {
        if (!TabThreadPool.isMainThread()) {
            TabThreadPool.runOnUiThread { bindState(tab, isSelected, isSplitView) }
            return
        }
        val stepText = if (tab.isRunning) tab.currentStep.label else "Idle"
        if (lastStepText != stepText || lastIsSplitView != isSplitView) {
            lastStepText = stepText
            titleView.text = if (!isSplitView && tab.isRunning) stepText else if (tab.isRunning) "Live" else "Idle"
        }
        if (lastCompletedCount != tab.completedCount) {
            lastCompletedCount = tab.completedCount
            countPill.text = "${tab.completedCount}"
        }

        val hasError = tab.lastError != null
        if (lastIsRunning != tab.isRunning || lastHasError != hasError) {
            val dotColor = when {
                tab.isRunning -> AndroidColor.parseColor("#10B981")
                hasError -> AndroidColor.parseColor("#FF7F50")
                else -> AndroidColor.parseColor("#64748B")
            }
            (statusDot.background as? GradientDrawable)?.setColor(dotColor)
            (statusGlow.background as? GradientDrawable)?.setColor(colorMix(dotColor, if (tab.isRunning || hasError) 0.42f else 0.16f))
        }

        val urlBlank = tab.currentWebUrl.isBlank() || tab.currentWebUrl == "about:blank"
        if (lastIsRunning != tab.isRunning || lastUrlBlank != urlBlank) {
            lastUrlBlank = urlBlank
            val showShimmer = !tab.isRunning && urlBlank
            shimmerOverlay.visibility = if (showShimmer) VISIBLE else GONE
        }

        if (lastIsRunning != tab.isRunning || lastIsSelected != isSelected) {
            val strokeColor = when {
                tab.isRunning && isSelected -> accentColor
                tab.isRunning -> colorMix(accentColor, 0.72f)
                isSelected -> AndroidColor.parseColor("#8A2BE2")
                else -> AndroidColor.parseColor("#25283D")
            }
            borderDrawable.setStroke(
                context.dpPx(if (tab.isRunning || isSelected) 1.5f else 1f),
                strokeColor
            )
        }

        if (lastIsRunning != tab.isRunning) {
            toggleBtn.text = if (tab.isRunning) "Stop" else "Run"
            (toggleBtn.background as? GradientDrawable)?.setColor(
                if (tab.isRunning) AndroidColor.parseColor("#4C1D24") else accentFillColor
            )
            toggleBtn.setTextColor(
                if (tab.isRunning) AndroidColor.parseColor("#FCA5A5") else AndroidColor.parseColor("#F5F5F5")
            )
            wipeBtn.isEnabled = !tab.isRunning
            wipeBtn.alpha = if (tab.isRunning) 0.35f else 1f
        }

        if (lastIsSplitView != isSplitView) {
            focusBtn.text = if (isSplitView) "Zoom" else "Grid"
            splitScaleActive = isSplitView
        }

        lastIsRunning = tab.isRunning
        lastHasError = hasError
        lastIsSelected = isSelected
        lastIsSplitView = isSplitView
    }

    override fun onDetachedFromWindow() {
        webSlot.removeCallbacks(pendingScaleSync)
        onSelectPane = null
        onToggleRunPane = null
        onWipePane = null
        onToggleFocusPane = null
        super.onDetachedFromWindow()
    }

    private fun colorMix(color: Int, alphaFraction: Float): Int {
        val a = (255 * alphaFraction).roundToInt().coerceIn(0, 255)
        return AndroidColor.argb(a, AndroidColor.red(color), AndroidColor.green(color), AndroidColor.blue(color))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = !allowUserTouch
}

private class MultiPaneLayout(context: Context) : FrameLayout(context) {
    var splitMode: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private val pendingLayoutScaleSync = Runnable {
        for (i in 0 until childCount) {
            (getChildAt(i) as? TabWebContainer)?.syncWebViewScale()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        if (w <= 0 || h <= 0 || childCount == 0) return

        val gapPx = (5f * resources.displayMetrics.density).roundToInt()
        if (splitMode && childCount >= 4) {
            val colW = ((w - gapPx) / 2).coerceAtLeast(1)
            val rightW = (w - colW - gapPx).coerceAtLeast(1)
            val rowH = ((h - gapPx) / 2).coerceAtLeast(1)
            val bottomH = (h - rowH - gapPx).coerceAtLeast(1)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val slotIdx = (child as? TabWebContainer)?.tabIndex ?: i
                val cw = if (slotIdx % 2 == 0) colW else rightW
                val ch = if (slotIdx < 2) rowH else bottomH
                child.measure(
                    MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY)
                )
            }
        } else {
            val wSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val hSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            for (i in 0 until childCount) {
                getChildAt(i).measure(wSpec, hSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0 || childCount == 0) return

        for (i in 0 until childCount) {
            (getChildAt(i) as? TabWebContainer)?.hostWidthPx = w
        }

        val gapPx = (5f * resources.displayMetrics.density).roundToInt()
        if (splitMode && childCount >= 4) {
            val colW = ((w - gapPx) / 2).coerceAtLeast(1)
            val rightW = (w - colW - gapPx).coerceAtLeast(1)
            val rowH = ((h - gapPx) / 2).coerceAtLeast(1)
            val bottomH = (h - rowH - gapPx).coerceAtLeast(1)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val slotIdx = (child as? TabWebContainer)?.tabIndex ?: i
                when (slotIdx) {
                    0 -> child.layout(0, 0, colW, rowH)
                    1 -> child.layout(colW + gapPx, 0, colW + gapPx + rightW, rowH)
                    2 -> child.layout(0, rowH + gapPx, colW, rowH + gapPx + bottomH)
                    else -> child.layout(colW + gapPx, rowH + gapPx, colW + gapPx + rightW, rowH + gapPx + bottomH)
                }
            }
        } else {
            for (i in 0 until childCount) {
                getChildAt(i).layout(0, 0, w, h)
            }
        }
        removeCallbacks(pendingLayoutScaleSync)
        post(pendingLayoutScaleSync)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(pendingLayoutScaleSync)
        super.onDetachedFromWindow()
    }
}

private class MultiWebViewHost(
    val root: MultiPaneLayout,
    val containers: List<TabWebContainer>,
    val webViews: MutableList<WebView?>,
    val epochs: MutableList<Int>,
    var isSplitView: Boolean = true,
    var safeIndex: Int = 0,
    var isRunnerVisible: Boolean = true,
    var lastAppliedSplitView: Boolean? = null,
    var lastAppliedSafeIndex: Int = -1,
    var lastAppliedRunnerVisible: Boolean? = null
)

private fun layoutMultiContainers(
    host: MultiWebViewHost,
    isSplitView: Boolean,
    safeIndex: Int,
    isRunnerVisible: Boolean,
    forceRefresh: Boolean = false
) {
    host.isSplitView = isSplitView
    host.safeIndex = safeIndex
    host.isRunnerVisible = isRunnerVisible
    host.root.splitMode = isSplitView

    val modeOrSelectionChanged = forceRefresh ||
        host.lastAppliedSplitView != isSplitView ||
        host.lastAppliedSafeIndex != safeIndex ||
        host.lastAppliedRunnerVisible != isRunnerVisible
    if (!modeOrSelectionChanged) return

    host.lastAppliedSplitView = isSplitView
    host.lastAppliedSafeIndex = safeIndex
    host.lastAppliedRunnerVisible = isRunnerVisible

    if (isSplitView && host.containers.size >= 4) {
        host.containers.forEach { container ->
            if (container.alpha != 1f) container.alpha = 1f
            if (container.visibility != View.VISIBLE) container.visibility = View.VISIBLE
            container.allowUserTouch = isRunnerVisible
        }
        if (isRunnerVisible) {
            host.webViews.forEach { wv ->
                if (!WebViewLifecycleManager.isDestroyed(wv)) {
                    runCatching { wv?.onResume() }
                }
            }
        }
    } else {
        host.containers.forEachIndexed { idx, container ->
            val isSelected = idx == safeIndex
            val targetVisibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            val targetAlpha = if (isSelected) 1f else 0f
            if (container.visibility != targetVisibility) container.visibility = targetVisibility
            if (container.alpha != targetAlpha) container.alpha = targetAlpha
            container.allowUserTouch = isRunnerVisible && isSelected
        }
        if (isRunnerVisible) {
            val activeWv = host.webViews.getOrNull(safeIndex)
            if (!WebViewLifecycleManager.isDestroyed(activeWv)) {
                runCatching { activeWv?.onResume() }
            }
        }
    }
    host.root.requestLayout()
    host.root.post {
        host.containers.forEach { it.syncWebViewScale(force = forceRefresh) }
    }
}

@Composable
fun RunnerScreen(
    tabStates: List<RunnerTabUiState>,
    activeTabIndex: Int,
    tabWebViewEpochs: List<Int>,
    savedPassword: String,
    selectedCountry: Country2Fa,
    telegramConfig: TelegramChannelConfig = TelegramChannelConfig(),
    hasJoinedTelegram: Boolean = false,
    activeExtensionCount: Int = 0,
    isRunnerVisible: Boolean = true,
    onOpenExtensions: () -> Unit = {},
    onGridModeChanged: (Boolean) -> Unit = {},
    onTelegramOpened: (String) -> Unit = {},
    onSelectTab: (Int) -> Unit,
    onAttachWebView: (Int, WebView) -> Unit,
    onDetachWebView: (Int, WebView) -> Unit,
    onPasswordChange: (String) -> Unit,
    onCountryChange: (Country2Fa) -> Unit,
    onStartTab: (Int, String, Country2Fa) -> Unit,
    onStopTab: (Int) -> Unit,
    onStartAll: (String, Country2Fa) -> Unit,
    onStopAll: () -> Unit,
    onWipeTab: (Int) -> Unit,
    onClearTabLogs: (Int) -> Unit,
    mailProxyEnabled: Boolean = false,
    activeProxyLabel: String = "Direct",
    onToggleMailProxy: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val safeIndex = activeTabIndex.coerceIn(0, (tabStates.size - 1).coerceAtLeast(0))
    val activeTab = tabStates.getOrNull(safeIndex) ?: RunnerTabUiState(tabIndex = 0, title = "Tab 1")
    val anyTabRunning = tabStates.any { it.isRunning }
    val allTabsRunning = tabStates.isNotEmpty() && tabStates.all { it.isRunning }
    val runningCount = remember(tabStates) { tabStates.count { it.isRunning } }
    val totalCompleted = remember(tabStates) { tabStates.sumOf { it.completedCount } }
    val errorTabCount = remember(tabStates) { tabStates.count { it.lastError != null } }

    var hostHolder by remember { mutableStateOf<MultiWebViewHost?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            hostHolder?.let { host ->
                host.webViews.forEachIndexed { idx, wv ->
                    if (wv != null) {
                        onDetachWebView(idx, wv)
                        WebViewLifecycleManager.destroyWebView(wv)
                    }
                }
                host.webViews.replaceAll { null }
            }
            hostHolder = null
        }
    }

    var passwordText by remember(savedPassword) { mutableStateOf(savedPassword) }
    var passwordVisible by remember { mutableStateOf(false) }
    var isSplitView by remember { mutableStateOf(true) }
    var hudExpanded by remember { mutableStateOf(true) }
    var statsExpanded by remember { mutableStateOf(true) }
    var wasAnyRunning by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    var countrySearch by remember { mutableStateOf("") }
    val logListState = rememberLazyListState()

    LaunchedEffect(isSplitView) {
        onGridModeChanged(isSplitView)
    }

    // Auto-fold HUD & Global Stats when automation starts so the 4-tab Quad View gets maximum height
    LaunchedEffect(anyTabRunning) {
        if (anyTabRunning && !wasAnyRunning) {
            hudExpanded = false
            statsExpanded = false
        }
        wasAnyRunning = anyTabRunning
    }

    val activeLogs = activeTab.logs
    val lastLog = activeLogs.lastOrNull()
    LaunchedEffect(safeIndex, lastLog?.id, logsExpanded) {
        if (logsExpanded && activeLogs.isNotEmpty()) {
            logListState.animateScrollToItem(activeLogs.lastIndex)
        }
    }

    val tabAccent = when (safeIndex) {
        0 -> ElectricVioletSoft
        1 -> CyanTertiary
        2 -> SunsetOrange
        else -> EmeraldPrimary
    }
    val tabAccentBright = when (safeIndex) {
        0 -> ElectricVioletSoft
        1 -> CyanBright
        2 -> SunsetOrange
        else -> EmeraldBright
    }
    val tabContainerAccent = when (safeIndex) {
        0 -> VioletContainer
        1 -> CyanContainer
        2 -> AmberContainer
        else -> EmeraldContainer
    }

    val systemHealth = remember(tabStates, errorTabCount) {
        val base = 0.98f
        (base - errorTabCount * 0.12f).coerceIn(0.25f, 1f)
    }
    val successRate = remember(totalCompleted, errorTabCount) {
        val totalAttempts = (totalCompleted + errorTabCount).coerceAtLeast(0)
        if (totalAttempts == 0) {
            if (anyTabRunning) 0.92f else 1.0f
        } else {
            (totalCompleted.toFloat() / totalAttempts.toFloat()).coerceIn(0.1f, 1f)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(SpacePureBlack, SpaceDeepNavy, SpacePureBlack)
                )
            )
    ) {
        val isCompactScreen = maxHeight < 540.dp
        val showGlobalStats = statsExpanded && !isCompactScreen

        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Top Header ("NEXUS AUTOMATION" gradient branding + glowing badge)
            NexusTopHeader(
                anyRunning = anyTabRunning,
                runningCount = runningCount,
                licenseValid = true,
                licenseLabel = if (anyTabRunning) "LIVE" else "READY",
                statsExpanded = showGlobalStats,
                onToggleStats = { statsExpanded = !statsExpanded },
                onOpenLicense = {},
                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
            )

            // 2. Global Stats Dashboard Card (System Health bar + Canvas Ring Chart)
            if (showGlobalStats) {
                GlobalStatsDashboardCard(
                    systemHealthPercent = systemHealth,
                    successRatePercent = successRate,
                    totalCompleted = totalCompleted,
                    runningCount = runningCount,
                    proxyLabel = activeProxyLabel,
                    proxyEnabled = mailProxyEnabled,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            if (telegramConfig.hasConfiguredChannel() && !anyTabRunning && !isCompactScreen) {
                TopTelegramChannelBar(
                    config = telegramConfig,
                    hasJoined = hasJoinedTelegram,
                    onChannelOpened = onTelegramOpened,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            // 3. 4-Tab Selector Strip + Quick 4x Batch Trigger
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FrostedGlassCard(
                    modifier = Modifier.weight(1f),
                    cornerRadius = 24.dp,
                    contentPadding = PaddingValues(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tabStates.forEach { tab ->
                            val isSelected = tab.tabIndex == safeIndex
                            val accent = when (tab.tabIndex) {
                                0 -> ElectricVioletSoft
                                1 -> CyanBright
                                2 -> SunsetOrange
                                else -> EmeraldBright
                            }
                            val borderColor by animateColorAsState(
                                targetValue = when {
                                    isSelected -> accent.copy(alpha = 0.92f)
                                    tab.isRunning -> accent.copy(alpha = 0.5f)
                                    else -> Color.White.copy(alpha = 0.06f)
                                },
                                animationSpec = tween(220),
                                label = "tab_border_${tab.tabIndex}"
                            )
                            val cardShape = RoundedCornerShape(18.dp)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(cardShape)
                                    .background(
                                        if (isSelected) {
                                            Brush.verticalGradient(
                                                listOf(
                                                    ElectricViolet.copy(alpha = 0.25f),
                                                    SpaceGlassElevated
                                                )
                                            )
                                        } else {
                                            Brush.verticalGradient(
                                                listOf(
                                                    SpaceDeepNavy.copy(alpha = 0.72f),
                                                    SpacePureBlack.copy(alpha = 0.55f)
                                                )
                                            )
                                        }
                                    )
                                    .border(1.dp, borderColor, cardShape)
                                    .clickable { onSelectTab(tab.tabIndex) }
                                    .padding(horizontal = 4.dp, vertical = 3.dp)
                                    .testTag("runner_tab_${tab.tabIndex + 1}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        tab.isRunning -> EmeraldBright
                                                        tab.lastError != null -> SunsetOrange
                                                        else -> MutedNebula.copy(alpha = 0.55f)
                                                    }
                                                )
                                        )
                                        Text(
                                            text = "T${tab.tabIndex + 1}",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFamily = InterFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.5.sp
                                            ),
                                            color = if (isSelected) SoftWhite else MutedNebula,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Surface(
                                            color = accent.copy(alpha = if (isSelected) 0.24f else 0.14f),
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            Text(
                                                text = "${tab.completedCount}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 9.5.sp
                                                ),
                                                color = accent,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (tab.isRunning) tab.currentStep.label else "Idle",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 8.5.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = if (tab.isRunning) accent else MutedNebula.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Giant Pill-shaped Primary Start/Stop Automation Trigger
                NexusGradientActionButton(
                    label = if (allTabsRunning) "Stop All" else if (isCompactScreen) "Start" else "Start All",
                    icon = if (allTabsRunning) AppIcons.Stop else AppIcons.Bolt,
                    isRunning = allTabsRunning,
                    onClick = {
                        if (allTabsRunning) {
                            onStopAll()
                        } else {
                            onStartAll(passwordText, selectedCountry)
                        }
                    },
                    height = 50.dp,
                    modifier = Modifier.testTag(
                        if (allTabsRunning) "runner_stop_all_button" else "runner_start_all_button"
                    )
                )
            }

            // 4. Frosted Glass Command Center HUD + Split/Focus Toggle
            FrostedGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                cornerRadius = 24.dp,
                highlighted = activeTab.isRunning,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                @Composable
                fun HudTitleAndStatus(modifier: Modifier = Modifier) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = modifier.clipToBounds()
                    ) {
                        Surface(
                            color = tabContainerAccent.copy(alpha = 0.78f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.border(
                                1.dp,
                                tabAccent.copy(alpha = 0.5f),
                                RoundedCornerShape(10.dp)
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                if (activeTab.isIsolatedProfile) {
                                    Icon(
                                        imageVector = AppIcons.Shield,
                                        contentDescription = "Isolated profile",
                                        tint = tabAccentBright,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                                Text(
                                    text = "T${safeIndex + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = tabAccentBright,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTab.currentStep.label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = InterFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp
                                ),
                                color = SoftWhite,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeTab.currentWebUrl.ifBlank {
                                    "${countryFlagEmoji(selectedCountry.code)} ${selectedCountry.code} ${selectedCountry.dialCode} • ${if (mailProxyEnabled) "Proxy $activeProxyLabel" else "Direct"}"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MutedNebula,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                @Composable
                fun HudQuickPills() {
                    val proxyShape = RoundedCornerShape(14.dp)
                    Surface(
                        color = if (mailProxyEnabled) EmeraldContainer.copy(alpha = 0.72f) else SpaceDeepNavy.copy(alpha = 0.8f),
                        shape = proxyShape,
                        modifier = Modifier
                            .height(48.dp)
                            .bouncePressScale()
                            .clip(proxyShape)
                            .border(
                                1.dp,
                                if (mailProxyEnabled) EmeraldPrimary.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.14f),
                                proxyShape
                            )
                            .clickable { onToggleMailProxy(!mailProxyEnabled) }
                            .testTag("runner_header_proxy_toggle_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 9.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Public,
                                    contentDescription = if (mailProxyEnabled) "Proxy ON, tap to turn OFF" else "Proxy OFF, tap to turn ON",
                                    tint = if (mailProxyEnabled) EmeraldBright else MutedNebula,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = if (mailProxyEnabled) "Proxy ON" else "Proxy OFF",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (mailProxyEnabled) EmeraldBright else MutedNebula,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    Surface(
                        color = if (activeExtensionCount > 0) VioletContainer.copy(alpha = 0.78f) else SpaceDeepNavy.copy(alpha = 0.78f),
                        shape = proxyShape,
                        modifier = Modifier
                            .height(48.dp)
                            .bouncePressScale()
                            .clip(proxyShape)
                            .border(
                                1.dp,
                                if (activeExtensionCount > 0) ElectricViolet.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.14f),
                                proxyShape
                            )
                            .clickable { onOpenExtensions() }
                            .testTag("runner_extensions_pill")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 9.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Extension,
                                    contentDescription = "Manage browser extensions",
                                    tint = if (activeExtensionCount > 0) ElectricVioletSoft else MutedNebula,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "$activeExtensionCount",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (activeExtensionCount > 0) ElectricVioletSoft else MutedNebula,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    Surface(
                        color = if (isSplitView) VioletContainer.copy(alpha = 0.75f) else CyanContainer.copy(alpha = 0.72f),
                        shape = proxyShape,
                        modifier = Modifier
                            .height(48.dp)
                            .bouncePressScale()
                            .clip(proxyShape)
                            .border(
                                1.dp,
                                if (isSplitView) ElectricViolet.copy(alpha = 0.6f) else CyanTertiary.copy(alpha = 0.6f),
                                proxyShape
                            )
                            .clickable { isSplitView = !isSplitView }
                            .testTag("toggle_split_view_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 9.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSplitView) AppIcons.Splitscreen else AppIcons.Fullscreen,
                                    contentDescription = if (isSplitView) "4x grid active, tap for focus view" else "Focus view active, tap for 4x grid",
                                    tint = if (isSplitView) ElectricVioletSoft else CyanBright,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (isSplitView) "4x Grid" else "Focus",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSplitView) ElectricVioletSoft else CyanBright,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                @Composable
                fun HudIconActions() {
                    if (!hudExpanded) {
                        IconButton(
                            onClick = {
                                if (activeTab.isRunning) {
                                    onStopTab(safeIndex)
                                } else {
                                    onStartTab(safeIndex, passwordText, selectedCountry)
                                }
                            },
                            modifier = Modifier.testTag("quick_toggle_tab_button")
                        ) {
                            Icon(
                                imageVector = if (activeTab.isRunning) AppIcons.Stop else AppIcons.PlayArrow,
                                contentDescription = if (activeTab.isRunning) "Stop active tab" else "Start active tab",
                                tint = if (activeTab.isRunning) CrimsonError else tabAccentBright
                            )
                        }
                        IconButton(
                            onClick = { onWipeTab(safeIndex) },
                            enabled = !activeTab.isRunning,
                            modifier = Modifier.testTag("quick_wipe_tab_button")
                        ) {
                            Icon(
                                imageVector = AppIcons.CleaningServices,
                                contentDescription = "Wipe active tab cookies",
                                tint = if (!activeTab.isRunning) CyanBright else MutedNebula.copy(alpha = 0.4f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { hudExpanded = !hudExpanded },
                        modifier = Modifier.testTag("toggle_hud_button")
                    ) {
                        Icon(
                            imageVector = if (hudExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                            contentDescription = if (hudExpanded) "Collapse controls" else "Expand controls",
                            tint = SoftWhite
                        )
                    }
                }

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxWidth < 520.dp) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HudTitleAndStatus(modifier = Modifier.weight(1f))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    HudIconActions()
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HudQuickPills()
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HudTitleAndStatus(modifier = Modifier.weight(1f))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                HudQuickPills()
                                HudIconActions()
                            }
                        }
                    }
                }

                if (hudExpanded) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        // Sleek iOS-style Password Input Field
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = {
                                passwordText = it
                                onPasswordChange(it)
                            },
                            enabled = !anyTabRunning,
                            label = {
                                Text(
                                    if (anyTabRunning) "Account Password (locked)"
                                    else "Account Password (min 6 chars)"
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Lock,
                                    contentDescription = null,
                                    tint = ElectricVioletSoft,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.testTag("toggle_password_visibility")
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) {
                                            AppIcons.VisibilityOff
                                        } else {
                                            AppIcons.Visibility
                                        },
                                        contentDescription = "Toggle password visibility",
                                        tint = MutedNebula
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = SpacePureBlack.copy(alpha = 0.65f),
                                unfocusedContainerColor = SpaceDeepNavy.copy(alpha = 0.55f),
                                focusedBorderColor = ElectricViolet,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                                focusedLabelColor = ElectricVioletSoft,
                                unfocusedLabelColor = MutedNebula,
                                focusedTextColor = SoftWhite,
                                unfocusedTextColor = SoftWhite
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("runner_password_input")
                        )

                        // Interactive Country Flag Chips (🇧🇩 BD, 🇨🇦 CA, 🇺🇸 US prioritized) + All Picker
                        val priorityCodes = listOf("BD", "CA", "US")
                        val orderedCountries = remember(selectedCountry) {
                            val top = buildList {
                                add(selectedCountry)
                                priorityCodes.forEach { code ->
                                    Country2Fa.entries.firstOrNull { it.code == code && it != selectedCountry }?.let { add(it) }
                                }
                            }
                            top + Country2Fa.entries.filter { it !in top }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = {
                                    if (!anyTabRunning) {
                                        countrySearch = ""
                                        showCountryPicker = true
                                    }
                                },
                                enabled = !anyTabRunning,
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.Public,
                                        contentDescription = "All countries",
                                        tint = SunsetOrange,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = "All (${Country2Fa.entries.size})",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                },
                                shape = RoundedCornerShape(16.dp),
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = SpaceDeepNavy.copy(alpha = 0.85f),
                                    labelColor = SoftWhite
                                ),
                                border = AssistChipDefaults.assistChipBorder(
                                    enabled = !anyTabRunning,
                                    borderColor = Color.White.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .testTag("open_country_picker_button")
                            )
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                items(orderedCountries, key = { it.code }) { country ->
                                    val selected = selectedCountry == country
                                    FilterChip(
                                        selected = selected,
                                        onClick = { if (!anyTabRunning) onCountryChange(country) },
                                        enabled = !anyTabRunning,
                                        label = {
                                            Text(
                                                text = "${countryFlagEmoji(country.code)} ${country.code} ${country.dialCode}",
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        shape = RoundedCornerShape(16.dp),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = ElectricViolet.copy(alpha = 0.30f),
                                            selectedLabelColor = SoftWhite,
                                            containerColor = SpaceDeepNavy.copy(alpha = 0.72f),
                                            labelColor = MutedNebula
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = !anyTabRunning,
                                            selected = selected,
                                            borderColor = Color.White.copy(alpha = 0.12f),
                                            selectedBorderColor = SunsetOrange.copy(alpha = 0.8f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 40.dp)
                                            .testTag("country_chip_${country.code.lowercase()}")
                                    )
                                }
                            }
                        }

                        // Primary Tab Action CTA ("Start Automation" / "Stop") + Wipe + Proxy Switch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NexusGradientActionButton(
                                label = if (activeTab.isRunning) {
                                    "${stringResource(R.string.stop_task)} T${safeIndex + 1}"
                                } else {
                                    "Start Automation • T${safeIndex + 1}"
                                },
                                icon = if (activeTab.isRunning) AppIcons.Stop else AppIcons.PlayArrow,
                                isRunning = activeTab.isRunning,
                                onClick = {
                                    if (activeTab.isRunning) {
                                        onStopTab(safeIndex)
                                    } else {
                                        onStartTab(safeIndex, passwordText, selectedCountry)
                                    }
                                },
                                height = 48.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(if (activeTab.isRunning) "runner_stop_button" else "runner_start_button")
                            )

                            OutlinedButton(
                                onClick = { onWipeTab(safeIndex) },
                                enabled = !activeTab.isRunning,
                                shape = RoundedCornerShape(24.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = SpaceDeepNavy.copy(alpha = 0.72f),
                                    contentColor = SoftWhite
                                ),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = 1.dp,
                                    color = Color.White.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .bouncePressScale(enabled = !activeTab.isRunning)
                                    .testTag("runner_wipe_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.CleaningServices,
                                    contentDescription = "Wipe this tab cookies and session",
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Wipe",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }

                        if (!isCompactScreen) {
                            // Device & Mail Proxy Pool ON/OFF Toggle (26 IPs)
                            Surface(
                                color = SpacePureBlack.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = 1.dp,
                                        color = if (mailProxyEnabled) EmeraldPrimary.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.12f),
                                        shape = RoundedCornerShape(18.dp)
                                    )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.Public,
                                            contentDescription = null,
                                            tint = if (mailProxyEnabled) EmeraldBright else MutedNebula,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Column {
                                            Text(
                                                text = "Device & Mail Proxy",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = SoftWhite,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (mailProxyEnabled) {
                                                    "Active: $activeProxyLabel • 26 IPs"
                                                } else {
                                                    "Direct connection (WebView & TempMail)"
                                                },
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = if (mailProxyEnabled) EmeraldBright.copy(alpha = 0.9f) else MutedNebula,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = { onToggleMailProxy(!mailProxyEnabled) },
                                        shape = RoundedCornerShape(16.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = if (mailProxyEnabled) EmeraldContainer.copy(alpha = 0.8f) else SpaceDeepNavy,
                                            contentColor = if (mailProxyEnabled) EmeraldBright else MutedNebula
                                        ),
                                        border = androidx.compose.foundation.BorderStroke(
                                            width = 1.dp,
                                            color = if (mailProxyEnabled) EmeraldPrimary.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.16f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .bouncePressScale()
                                            .testTag("runner_proxy_toggle_button")
                                    ) {
                                        Text(
                                            text = if (mailProxyEnabled) "Proxy ON" else "Proxy OFF",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 5. Quad View (T1-T4) 2x2 Rounded Glass Panes (or Focus Mode)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .clipToBounds()
            ) {
                AndroidView(
                    factory = { ctx ->
                        val root = MultiPaneLayout(ctx).apply {
                            clipChildren = true
                            clipToPadding = true
                            setBackgroundColor(AndroidColor.TRANSPARENT)
                            splitMode = isSplitView
                        }
                        val tabCount = 4
                        val containers = List(tabCount) { idx ->
                            TabWebContainer(ctx, idx).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                visibility = View.VISIBLE
                            }
                        }
                        val webViews = MutableList<WebView?>(tabCount) { null }
                        val epochs = MutableList(tabCount) { idx -> tabWebViewEpochs.getOrElse(idx) { 0 } }
                        containers.forEachIndexed { idx, container ->
                            val wv = WebView(ctx).apply {
                                setBackgroundColor(AndroidColor.parseColor("#0A0B10"))
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                            container.webSlot.addView(wv, 0)
                            root.addView(container)
                            webViews[idx] = wv
                            onAttachWebView(idx, wv)
                        }
                        val host = MultiWebViewHost(
                            root = root,
                            containers = containers,
                            webViews = webViews,
                            epochs = epochs,
                            isSplitView = isSplitView,
                            safeIndex = safeIndex,
                            isRunnerVisible = isRunnerVisible
                        )
                        root.post {
                            layoutMultiContainers(host, host.isSplitView, host.safeIndex, host.isRunnerVisible, forceRefresh = true)
                            containers.forEach { it.syncWebViewScale() }
                        }
                        hostHolder = host
                        root
                    },
                    update = { _ ->
                        val host = hostHolder ?: return@AndroidView
                        var anyRebuilt = false
                        for (idx in host.containers.indices) {
                            val container = host.containers[idx]
                            val targetEpoch = tabWebViewEpochs.getOrElse(idx) { 0 }
                            if (host.epochs[idx] != targetEpoch) {
                                anyRebuilt = true
                                host.epochs[idx] = targetEpoch
                                val oldWv = host.webViews[idx]
                                if (oldWv != null) {
                                    runCatching { onDetachWebView(idx, oldWv) }
                                    container.webSlot.removeView(oldWv)
                                    WebViewLifecycleManager.destroyWebView(oldWv)
                                }
                                val freshWv = WebView(host.root.context).apply {
                                    setBackgroundColor(AndroidColor.parseColor("#0A0B10"))
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                                container.webSlot.addView(freshWv, 0)
                                host.webViews[idx] = freshWv
                                onAttachWebView(idx, freshWv)
                                container.syncWebViewScale(force = true)
                                if (!WebViewLifecycleManager.isDestroyed(freshWv)) {
                                    runCatching { freshWv.onResume() }
                                }
                                container.webSlot.post {
                                    if (!WebViewLifecycleManager.isDestroyed(freshWv)) {
                                        container.syncWebViewScale(force = true)
                                        runCatching {
                                            freshWv.onResume()
                                            freshWv.requestLayout()
                                            freshWv.invalidate()
                                        }
                                        container.requestLayout()
                                        host.root.requestLayout()
                                    }
                                }
                            }

                            val tab = tabStates.getOrNull(idx)
                                ?: RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}")
                            container.onSelectPane = { onSelectTab(idx) }
                            container.onToggleRunPane = {
                                if (tab.isRunning) {
                                    onStopTab(idx)
                                } else {
                                    onStartTab(idx, passwordText, selectedCountry)
                                }
                            }
                            container.onWipePane = { onWipeTab(idx) }
                            container.onToggleFocusPane = {
                                if (isSplitView) {
                                    onSelectTab(idx)
                                    isSplitView = false
                                } else {
                                    isSplitView = true
                                }
                            }
                            container.bindState(
                                tab = tab,
                                isSelected = idx == safeIndex,
                                isSplitView = isSplitView
                            )
                        }
                        layoutMultiContainers(host, isSplitView, safeIndex, isRunnerVisible, forceRefresh = anyRebuilt)
                    },
                    onRelease = { _ ->
                        hostHolder?.let { host ->
                            host.webViews.forEachIndexed { idx, wv ->
                                if (wv != null) {
                                    runCatching { onDetachWebView(idx, wv) }
                                    host.containers[idx].webSlot.removeView(wv)
                                    WebViewLifecycleManager.destroyWebView(wv)
                                }
                            }
                            host.webViews.replaceAll { null }
                        }
                        hostHolder = null
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                )
            }

            // 6. Frosted Glass Live Terminal Log Drawer with Typewriter animation & smooth auto-scroll
            FrostedGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                cornerRadius = 24.dp,
                borderBrush = GlassSubtleBorderBrush,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = AppIcons.Terminal,
                            contentDescription = null,
                            tint = tabAccentBright,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "T${safeIndex + 1} LOG",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = InterFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = tabAccentBright,
                            maxLines = 1,
                            softWrap = false
                        )
                        Surface(
                            color = tabContainerAccent.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "${activeLogs.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = SoftWhite,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                        if (!logsExpanded && lastLog != null) {
                            Box(modifier = Modifier.weight(1f)) {
                                TypewriterLogLine(
                                    logId = lastLog.id,
                                    fullText = lastLog.message,
                                    color = if (lastLog.isError) SunsetOrange else MutedNebula,
                                    isLatest = true
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onClearTabLogs(safeIndex) },
                            enabled = activeLogs.isNotEmpty(),
                            modifier = Modifier.testTag("clear_logs_button")
                        ) {
                            Icon(
                                imageVector = AppIcons.DeleteSweep,
                                contentDescription = "Clear tab logs",
                                tint = if (activeLogs.isNotEmpty()) {
                                    MutedNebula
                                } else {
                                    MutedNebula.copy(alpha = 0.28f)
                                },
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { logsExpanded = !logsExpanded },
                            modifier = Modifier.testTag("toggle_logs_button")
                        ) {
                            Icon(
                                imageVector = if (logsExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                contentDescription = if (logsExpanded) "Hide logs" else "Show logs",
                                tint = SoftWhite
                            )
                        }
                    }
                }

                if (logsExpanded) {
                    LazyColumn(
                        state = logListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(84.dp)
                            .padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(SpacePureBlack.copy(alpha = 0.78f))
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.1f),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (activeLogs.isEmpty()) {
                            item {
                                Text(
                                    text = "Tab ${safeIndex + 1} ready. Tap Start Automation to watch live logs.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MutedNebula
                                )
                            }
                        } else {
                            itemsIndexed(activeLogs, key = { _, item -> item.id }) { idx, log ->
                                val msgLower = log.message.lowercase()
                                val logColor = when {
                                    log.isError -> SunsetOrange
                                    msgLower.contains("saved account") || msgLower.contains("completed") -> EmeraldBright
                                    msgLower.contains("cleared") -> CyanBright
                                    else -> SoftWhite
                                }
                                TypewriterLogLine(
                                    logId = log.id,
                                    fullText = "[${log.timestamp}] ${log.message}",
                                    color = logColor,
                                    isLatest = idx == activeLogs.lastIndex
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCountryPicker) {
        val filteredCountries = remember(countrySearch) {
            val q = countrySearch.trim().lowercase()
            if (q.isBlank()) {
                Country2Fa.entries
            } else {
                Country2Fa.entries.filter {
                    it.displayName.lowercase().contains(q) ||
                        it.code.lowercase().contains(q) ||
                        it.dialCode.contains(q)
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showCountryPicker = false },
            containerColor = SpaceDeepNavy,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = "Select 2FA Country (${Country2Fa.entries.size})",
                    color = SoftWhite,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = countrySearch,
                        onValueChange = { countrySearch = it },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        leadingIcon = {
                            Icon(imageVector = AppIcons.Search, contentDescription = null, tint = ElectricVioletSoft)
                        },
                        placeholder = { Text("Search country or code (+880, CA, US...)") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricViolet,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
                            focusedTextColor = SoftWhite,
                            unfocusedTextColor = SoftWhite
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("country_search_input")
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredCountries, key = { it.code }) { country ->
                            val isSelected = country == selectedCountry
                            Surface(
                                color = if (isSelected) {
                                    ElectricViolet.copy(alpha = 0.28f)
                                } else {
                                    SpaceGlassDark
                                },
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) {
                                            SunsetOrange.copy(alpha = 0.75f)
                                        } else {
                                            Color.White.copy(alpha = 0.12f)
                                        },
                                        shape = RoundedCornerShape(18.dp)
                                    )
                                    .clickable {
                                        onCountryChange(country)
                                        showCountryPicker = false
                                    }
                                    .testTag("country_dialog_item_${country.code.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${countryFlagEmoji(country.code)} ${country.displayName} (${country.code})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = SoftWhite,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                        Text(
                                            text = country.dialCode,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MutedNebula
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = AppIcons.Check,
                                            contentDescription = "Selected",
                                            tint = SunsetOrange
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCountryPicker = false }) {
                    Text("Close", color = ElectricVioletSoft, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}
