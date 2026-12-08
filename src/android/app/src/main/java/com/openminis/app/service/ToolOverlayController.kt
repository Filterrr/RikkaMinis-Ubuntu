package com.openminis.app.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.repository.BackgroundSettingsRepository
import kotlin.math.abs

/**
 * T-overlay-bead: floating task overlay, redesigned as a compact pill
 * that collapses into a round bubble when it is dragged near an edge.
 *
 * Three visual states share one window:
 *
 *  - PILL    186 x 44 dp — badge + title + status + close glyph
 *  - BUBBLE   44 dp round — badge + status ring only, parked 6 dp from
 *                          whichever edge it snapped to
 *  - CARD    264 dp wide  — title, status, reply excerpt, Open / Dismiss
 *
 * Transitions are width/height animations on the same [WindowManager]
 * window, so there is no extra window and no re-attach flicker. The
 * decisions (which edge, does it collapse, where does the card go) live
 * in [OverlayGeometry] and are unit-tested on the JVM; this file only
 * paints them.
 *
 * Visibility/semantics are unchanged from the previous controller:
 * owned by [AgentForegroundService], shown only while a tool is running
 * or a completion is pending, tap opens the tracked session, drag moves
 * it, and the position (plus parked edge) persists across restarts.
 */
class ToolOverlayController(private val context: Context) {

    companion object {
        private const val TAG = "ToolOverlayController"

        // Porcelain Feather palette (day). Night uses the same hues with
        // the night surface behind them — see [applyPalette].
        private val DAY_PILL_BG = Color.argb(242, 251, 250, 246)
        private val DAY_PILL_STROKE = Color.argb(255, 233, 229, 217)
        private val DAY_INK = Color.parseColor("#16343F")
        private val DAY_INK_SOFT = Color.parseColor("#55686D")
        private val DAY_BADGE_BG = Color.parseColor("#F5F3EC")
        private val DAY_CARD_BG = Color.argb(248, 251, 250, 246)
        private val DAY_CARD_ACTION_BG = Color.parseColor("#E7EFEC")
        private val DAY_CARD_ACTION_INK = Color.parseColor("#24606B")

        private val NIGHT_PILL_BG = Color.argb(240, 24, 33, 36)
        private val NIGHT_PILL_STROKE = Color.argb(255, 52, 67, 71)
        private val NIGHT_INK = Color.parseColor("#E8EFEE")
        private val NIGHT_INK_SOFT = Color.parseColor("#93A8AC")
        private val NIGHT_BADGE_BG = Color.parseColor("#1B2528")
        private val NIGHT_CARD_BG = Color.argb(250, 22, 30, 33)
        private val NIGHT_CARD_ACTION_BG = Color.parseColor("#173336")
        private val NIGHT_CARD_ACTION_INK = Color.parseColor("#8ED9DB")

        private const val SHADOW_ELEVATION_DP = 10f
    }

    private enum class Shape { PILL, BUBBLE, CARD }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundRepo =
        (context.applicationContext as MinisApp).backgroundSettingsRepository

    private var container: FrameLayout? = null
    private var pillView: LinearLayout? = null
    private var bubbleView: FrameLayout? = null
    private var cardView: LinearLayout? = null

    private var badgeBg: View? = null
    private var badgeGlyph: ImageView? = null
    private var bubbleBadgeBg: View? = null
    private var bubbleGlyph: ImageView? = null
    private var pillTitle: TextView? = null
    private var pillStatus: TextView? = null
    private var cardTitle: TextView? = null
    private var cardStatus: TextView? = null
    private var cardBody: TextView? = null
    private var cardOpen: TextView? = null
    private var cardDismiss: TextView? = null

    private var ringView: RotatingRingView? = null
    private var bubbleRing: RotatingRingView? = null
    private var ringAnimator: ValueAnimator? = null
    private var bubbleRingAnimator: ValueAnimator? = null

    private var layoutParams: WindowManager.LayoutParams? = null
    private var shape = Shape.PILL
    private var anchor = OverlayGeometry.Edge.LEFT
    private var sizeAnimator: ValueAnimator? = null

    private var pendingSessionId: String? = null
    private var longPressRunnable: Runnable? = null
    private var longPressFired = false
    private var lastToolName: String? = null
    private var lastToolTitle: String? = null
    private var lastStatusText: String = ""
    private var lastOutcome: ToolOutcome = ToolOutcome.Unknown
    private var lastReplyExcerpt: String? = null
    private var lastRunning = false

    var onDismissByUser: (() -> Unit)? = null

    @Volatile
    var isShown: Boolean = false
        private set

    fun hasOverlayPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun show(
        toolName: String?,
        statusText: String,
        isRunning: Boolean = true,
        outcome: ToolOutcome = ToolOutcome.Unknown,
        replyExcerpt: String? = null,
        targetSessionId: String? = null,
        toolTitle: String? = null,
    ) {
        if (!hasOverlayPermission()) {
            if (isShown) hide()
            return
        }
        mainHandler.post {
            try {
                pendingSessionId = targetSessionId
                lastToolName = toolName
                lastToolTitle = toolTitle
                lastStatusText = statusText
                lastRunning = isRunning
                lastOutcome = outcome
                lastReplyExcerpt = replyExcerpt
                if (container == null) attach()
                renderContent()
            } catch (e: Throwable) {
                Log.w(TAG, "show failed: ${e.message}", e)
            }
        }
    }

    fun hide() {
        mainHandler.post {
            val v = container ?: return@post
            stopRingAnimation()
            sizeAnimator?.cancel()
            sizeAnimator = null
            try {
                windowManager.removeView(v)
            } catch (e: Throwable) {
                Log.w(TAG, "removeView failed: ${e.message}")
            }
            container = null
            pillView = null
            bubbleView = null
            cardView = null
            badgeBg = null
            badgeGlyph = null
            bubbleBadgeBg = null
            bubbleGlyph = null
            pillTitle = null
            pillStatus = null
            cardTitle = null
            cardStatus = null
            cardBody = null
            cardOpen = null
            cardDismiss = null
            ringView = null
            bubbleRing = null
            layoutParams = null
            isShown = false
        }
    }

    // ---------------------------------------------------------------- attach

    private fun attach() {
        anchor = if (backgroundRepo.getOverlayEdge() == BackgroundSettingsRepository.EDGE_RIGHT) {
            OverlayGeometry.Edge.RIGHT
        } else {
            OverlayGeometry.Edge.LEFT
        }

        val root = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val pill = buildPill()
        root.addView(pill, FrameLayout.LayoutParams(-1, -1))
        val bubble = buildBubble()
        root.addView(bubble, FrameLayout.LayoutParams(-1, -1))
        val card = buildCard()
        root.addView(card, FrameLayout.LayoutParams(-1, -2))
        container = root

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            dp(OverlayGeometry.PILL_WIDTH_DP),
            dp(OverlayGeometry.PILL_HEIGHT_DP),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // [T-overlay-bead-anchored-x] Horizontal placement is ALWAYS
            // derived from the parked edge, never restored verbatim. The
            // saved x was written for whatever width the window had at the
            // time (a 44dp bubble parked at screenWidth-50), so replaying it
            // into a fresh 186dp pill pushed most of the window off-screen —
            // the "only a sliver comes back" bug. Only the edge and the
            // vertical position are persisted; x follows the shape.
            val metrics = context.resources.displayMetrics
            val bead = dp(OverlayGeometry.PILL_HEIGHT_DP)
            val savedY = backgroundRepo.getOverlayY()
            x = OverlayGeometry.bubbleX(
                metrics.widthPixels,
                bead,
                anchor,
                metrics.density,
            )
            y = if (savedY >= 0) {
                OverlayGeometry.clampY(savedY, bead, metrics.heightPixels)
            } else {
                metrics.heightPixels - bead - dp(96)
            }
        }
        // [T-overlay-bead-first-paint] The opening shape MUST be resolved
        // before addView(). WindowManager copies LayoutParams when the window
        // is added, so mutating width/height/x afterwards does nothing until
        // an explicit updateViewLayout — the previous version did exactly
        // that and produced a 44dp bubble positioned by bubble X inside a
        // still-186dp-wide window, i.e. a sliver poking out of the screen
        // edge. Sizing the params up front also means no resize flash.
        // The bead ALWAYS opens collapsed. x is derived from the parked edge
        // above, so it is by definition inside the snap threshold; keeping a
        // collapse predicate here only produced a "pill sometimes, bubble
        // sometimes" first paint that the user could not predict.
        val dm = context.resources.displayMetrics
        val bead = dp(OverlayGeometry.PILL_HEIGHT_DP)
        params.width = bead
        params.height = bead
        params.x = OverlayGeometry.bubbleX(dm.widthPixels, bead, anchor, dm.density)
        params.y = OverlayGeometry.clampY(params.y, bead, dm.heightPixels)
        val openShape = Shape.BUBBLE
        layoutParams = params
        attachInteraction(root, params)
        try {
            windowManager.addView(root, params)
        } catch (e: Throwable) {
            Log.w(TAG, "addView failed: ${e.message}", e)
            container = null
            return
        }
        isShown = true
        applyShape(openShape)
        renderContent()
    }

    private fun buildPill(): View {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), 0, dp(4), 0)
            elevation = SHADOW_ELEVATION_DP * context.resources.displayMetrics.density
            background = pillBackground()
        }
        pillView = pill

        val badgeStack = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(OverlayGeometry.BADGE_SIZE_DP),
                dp(OverlayGeometry.BADGE_SIZE_DP),
            )
        }
        val badge = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DAY_BADGE_BG)
            }
        }
        badgeBg = badge
        badgeStack.addView(badge, FrameLayout.LayoutParams(-1, -1))

        val glyph = ImageView(context).apply {
            setImageResource(R.drawable.overlay_gull)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        badgeGlyph = glyph
        val glyphSize = dp(OverlayGeometry.GULL_SIZE_DP)
        badgeStack.addView(glyph, FrameLayout.LayoutParams(glyphSize, glyphSize, Gravity.CENTER))

        val ring = RotatingRingView(
            context,
            strokeWidthPx = dpFloat(1.2f),
            ringColor = OverlayGeometry.stateColorArgb(true, ToolOutcome.Unknown),
        ).apply {
            visibility = View.GONE
        }
        ringView = ring
        badgeStack.addView(
            ring,
            FrameLayout.LayoutParams(dp(OverlayGeometry.BADGE_SIZE_DP), dp(OverlayGeometry.BADGE_SIZE_DP), Gravity.CENTER),
        )

        pill.addView(badgeStack)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
                leftMargin = dp(8)
            }
        }
        val title = TextView(context).apply {
            setTextColor(DAY_INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        pillTitle = title
        textCol.addView(title)

        val status = TextView(context).apply {
            setTextColor(DAY_INK_SOFT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        pillStatus = status
        textCol.addView(status)
        pill.addView(textCol)

        // Close glyph: 14 dp visual, hit area padded out to the 44 dp
        // minimum touch target via an invisible wrapper.
        val closeWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(OverlayGeometry.MIN_TOUCH_TARGET_DP),
                dp(OverlayGeometry.MIN_TOUCH_TARGET_DP),
            )
            contentDescription = context.getString(R.string.overlay_dismiss)
            setOnClickListener { onUserDismiss() }
        }
        val close = CloseGlyphView(context)
        closeWrap.addView(
            close,
            FrameLayout.LayoutParams(dp(OverlayGeometry.CLOSE_GLYPH_DP), dp(OverlayGeometry.CLOSE_GLYPH_DP), Gravity.CENTER),
        )
        pill.addView(closeWrap)

        return pill
    }

    private fun buildBubble(): View {
        val bubble = FrameLayout(context).apply {
            visibility = View.GONE
            elevation = SHADOW_ELEVATION_DP * context.resources.displayMetrics.density
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DAY_PILL_BG)
                setStroke(dp(1), DAY_PILL_STROKE)
            }
        }
        bubbleView = bubble

        val badge = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DAY_BADGE_BG)
            }
        }
        bubbleBadgeBg = badge
        bubble.addView(badge, FrameLayout.LayoutParams(-1, -1))

        val glyph = ImageView(context).apply {
            setImageResource(R.drawable.overlay_gull)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        bubbleGlyph = glyph
        val glyphSize = dp(OverlayGeometry.GULL_SIZE_DP)
        bubble.addView(glyph, FrameLayout.LayoutParams(glyphSize, glyphSize, Gravity.CENTER))

        val ring = RotatingRingView(
            context,
            strokeWidthPx = dpFloat(1.6f),
            ringColor = OverlayGeometry.stateColorArgb(true, ToolOutcome.Unknown),
        ).apply {
            visibility = View.GONE
        }
        bubbleRing = ring
        bubble.addView(
            ring,
            FrameLayout.LayoutParams(
                dp(OverlayGeometry.PILL_HEIGHT_DP - 6),
                dp(OverlayGeometry.PILL_HEIGHT_DP - 6),
                Gravity.CENTER,
            ),
        )
        return bubble
    }

    private fun buildCard(): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(14), dp(16), dp(12))
            elevation = SHADOW_ELEVATION_DP * context.resources.displayMetrics.density
            background = GradientDrawable().apply {
                cornerRadius = dpFloat(OverlayGeometry.CARD_CORNER_DP.toFloat())
                setColor(DAY_CARD_BG)
                setStroke(dp(1), DAY_PILL_STROKE)
            }
        }
        cardView = card

        val title = TextView(context).apply {
            setTextColor(DAY_INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        cardTitle = title
        card.addView(title)

        val status = TextView(context).apply {
            setTextColor(DAY_INK_SOFT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        }
        cardStatus = status
        card.addView(status)

        val body = TextView(context).apply {
            setTextColor(DAY_INK_SOFT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        }
        cardBody = body
        card.addView(body)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
        }
        val open = TextView(context).apply {
            setText(context.getString(R.string.overlay_card_open))
            setTextColor(DAY_CARD_ACTION_INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dpFloat(15f)
                setColor(DAY_CARD_ACTION_BG)
            }
            setOnClickListener { onTap() }
        }
        cardOpen = open
        actions.addView(open)

        val dismiss = TextView(context).apply {
            setText(context.getString(R.string.overlay_dismiss))
            setTextColor(DAY_INK_SOFT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { onUserDismiss() }
        }
        cardDismiss = dismiss
        actions.addView(dismiss)
        card.addView(actions)

        return card
    }

    // --------------------------------------------------------------- render

    private fun renderContent() {
        val running = lastRunning
        val outcome = lastOutcome
        val stateColor = OverlayGeometry.stateColorArgb(running, outcome)
        val isNight = isNightMode()
        applyPalette(isNight)

        val label = displayLabel()
        val statusLine = statusLine(running, outcome)
        val reply = lastReplyExcerpt?.takeIf { !running && it.isNotBlank() }

        pillTitle?.text = label
        pillTitle?.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
        pillStatus?.text = statusLine
        pillStatus?.visibility = if (statusLine.isBlank()) View.GONE else View.VISIBLE

        // Night: the launcher gull is dark ink and would disappear on the
        // dark badge, so tint it to a soft porcelain white. Day: clear the
        // filter to keep the original two-tone gull.
        if (isNight) {
            val tint = Color.parseColor("#DCE7E5")
            badgeGlyph?.setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
            bubbleGlyph?.setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
        } else {
            badgeGlyph?.clearColorFilter()
            bubbleGlyph?.clearColorFilter()
        }

        ringView?.ringColor = stateColor
        ringView?.visibility = if (running) View.VISIBLE else View.GONE
        bubbleRing?.ringColor = stateColor
        bubbleRing?.visibility = if (running) View.VISIBLE else View.GONE
        if (running) startRingAnimation() else stopRingAnimation()

        badgeBg?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (isNight) NIGHT_BADGE_BG else DAY_BADGE_BG)
        }
        bubbleBadgeBg?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (isNight) NIGHT_BADGE_BG else DAY_BADGE_BG)
        }

        cardTitle?.text = label
        cardStatus?.text = statusLine
        cardBody?.text = reply ?: ""
        cardBody?.visibility = if (reply.isNullOrBlank()) View.GONE else View.VISIBLE

        // Collapsed bubble keeps no text at all — the icon plus the ring
        // colour is the whole state signal.
        bubbleView?.contentDescription = buildString {
            append(label)
            if (statusLine.isNotBlank()) {
                append(" · ")
                append(statusLine)
            }
        }

        // Auto-collapse once a completion is parked: the users' complaint
        // is that the old capsule kept half the screen while backgrounded.
        if (!running && shape == Shape.PILL && shouldAutoPark()) {
            transitionTo(Shape.BUBBLE, persistPosition = false)
        }
    }

    private fun displayLabel(): String =
        lastToolTitle?.takeIf { it.isNotBlank() } ?: toolDisplayLabel(lastToolName)

    private fun statusLine(running: Boolean, outcome: ToolOutcome): String {
        if (running) {
            return lastStatusText.takeIf {
                it.isNotBlank() && !it.equals("Idle", ignoreCase = true)
            } ?: context.getString(R.string.overlay_state_running)
        }
        return when (outcome) {
            ToolOutcome.Success -> context.getString(R.string.overlay_completion_completed)
            ToolOutcome.Error -> context.getString(R.string.overlay_completion_failed)
            ToolOutcome.Timeout -> context.getString(R.string.overlay_completion_timeout)
            ToolOutcome.Cancelled -> context.getString(R.string.overlay_completion_cancelled)
            ToolOutcome.Unknown -> ""
        }
    }

    private fun shouldAutoPark(): Boolean {
        val dm = context.resources.displayMetrics
        val params = layoutParams ?: return false
        return OverlayGeometry.shouldCollapse(params.x, params.width, dm.widthPixels, dm.density)
    }

    private fun applyPalette(night: Boolean) {
        val pillBg = if (night) NIGHT_PILL_BG else DAY_PILL_BG
        val stroke = if (night) NIGHT_PILL_STROKE else DAY_PILL_STROKE
        val ink = if (night) NIGHT_INK else DAY_INK
        val inkSoft = if (night) NIGHT_INK_SOFT else DAY_INK_SOFT
        val cardBg = if (night) NIGHT_CARD_BG else DAY_CARD_BG
        val actionBg = if (night) NIGHT_CARD_ACTION_BG else DAY_CARD_ACTION_BG
        val actionInk = if (night) NIGHT_CARD_ACTION_INK else DAY_CARD_ACTION_INK

        pillView?.background = pillBackground()
        bubbleView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(pillBg)
            setStroke(dp(1), stroke)
        }
        pillTitle?.setTextColor(ink)
        pillStatus?.setTextColor(inkSoft)
        cardTitle?.setTextColor(ink)
        cardStatus?.setTextColor(inkSoft)
        cardBody?.setTextColor(inkSoft)
        cardView?.background = GradientDrawable().apply {
            cornerRadius = dpFloat(OverlayGeometry.CARD_CORNER_DP.toFloat())
            setColor(cardBg)
            setStroke(dp(1), stroke)
        }
        cardOpen?.setTextColor(actionInk)
        cardOpen?.background = GradientDrawable().apply {
            cornerRadius = dpFloat(15f)
            setColor(actionBg)
        }
        cardDismiss?.setTextColor(inkSoft)
    }

    private fun pillBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dpFloat(OverlayGeometry.PILL_HEIGHT_DP / 2f)
        setColor(if (isNightMode()) NIGHT_PILL_BG else DAY_PILL_BG)
        setStroke(dp(1), if (isNightMode()) NIGHT_PILL_STROKE else DAY_PILL_STROKE)
    }

    private fun isNightMode(): Boolean {
        val mode = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    // ---------------------------------------------------------- transitions

    private fun transitionTo(target: Shape, persistPosition: Boolean) {
        if (shape == target) return
        val root = container ?: return
        val params = layoutParams ?: return
        val dm = context.resources.displayMetrics

        val fromW = params.width
        val fromH = params.height
        val toW = when (target) {
            Shape.PILL -> dp(OverlayGeometry.PILL_WIDTH_DP)
            Shape.BUBBLE -> dp(OverlayGeometry.PILL_HEIGHT_DP)
            Shape.CARD -> dp(OverlayGeometry.CARD_WIDTH_DP)
        }
        val toH = when (target) {
            Shape.PILL, Shape.BUBBLE -> dp(OverlayGeometry.PILL_HEIGHT_DP)
            Shape.CARD -> {
                // Measure the card at its final width so the height
                // animation lands exactly on the real content height.
                cardView?.measure(
                    View.MeasureSpec.makeMeasureSpec(toW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                cardView?.measuredHeight?.coerceAtLeast(dp(72)) ?: dp(120)
            }
        }

        val fromX = params.x
        val toX = when (target) {
            Shape.BUBBLE -> OverlayGeometry.bubbleX(dm.widthPixels, toW, anchor, dm.density)
            Shape.PILL -> if (anchor == OverlayGeometry.Edge.LEFT) {
                dp(OverlayGeometry.BUBBLE_EDGE_GAP_DP)
            } else {
                dm.widthPixels - toW - dp(OverlayGeometry.BUBBLE_EDGE_GAP_DP)
            }
            Shape.CARD -> OverlayGeometry.cardX(anchor, dm.widthPixels, toW, dm.density)
        }

        sizeAnimator?.cancel()
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = OverlayGeometry.SNAP_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val t = anim.animatedFraction
                params.width = (fromW + (toW - fromW) * t).toInt().coerceAtLeast(1)
                params.height = (fromH + (toH - fromH) * t).toInt().coerceAtLeast(1)
                params.x = (fromX + (toX - fromX) * t).toInt()
                try {
                    windowManager.updateViewLayout(root, params)
                } catch (e: Throwable) {
                    Log.w(TAG, "transition updateViewLayout failed: ${e.message}")
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    params.width = toW
                    params.height = toH
                    params.x = toX
                    try {
                        windowManager.updateViewLayout(root, params)
                    } catch (e: Throwable) {
                        Log.w(TAG, "transition final layout failed: ${e.message}")
                    }
                    applyShape(target)
                    if (persistPosition) backgroundRepo.setOverlayPosition(params.x, params.y)
                }
            })
            start()
        }
    }

    private fun applyShape(target: Shape) {
        shape = target
        when (target) {
            Shape.PILL -> {
                pillView?.visibility = View.VISIBLE
                bubbleView?.visibility = View.GONE
                cardView?.visibility = View.GONE
            }
            Shape.BUBBLE -> {
                pillView?.visibility = View.GONE
                bubbleView?.visibility = View.VISIBLE
                cardView?.visibility = View.GONE
            }
            Shape.CARD -> {
                pillView?.visibility = View.GONE
                bubbleView?.visibility = View.GONE
                cardView?.visibility = View.VISIBLE
                rebindCard()
            }
        }
        container?.requestLayout()
    }

    private fun rebindCard() {
        val dm = context.resources.displayMetrics
        val params = layoutParams ?: return
        if (!OverlayGeometry.cardFitsScreen(params.width, dm.widthPixels, dm.density)) {
            params.width = (dm.widthPixels - dp(OverlayGeometry.BUBBLE_EDGE_GAP_DP) * 2).coerceAtLeast(dp(160))
        }
        cardTitle?.text = displayLabel()
        cardStatus?.text = statusLine(lastRunning, lastOutcome)
        val reply = lastReplyExcerpt?.takeIf { !lastRunning && it.isNotBlank() }
        cardBody?.text = reply ?: ""
        cardBody?.visibility = if (reply.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    // ----------------------------------------------------------- interaction

    private fun attachInteraction(target: View, params: WindowManager.LayoutParams) {
        val slopPx = dpFloat(OverlayGeometry.DRAG_SLOP_DP.toFloat())
        var downX = 0f
        var downY = 0f
        var startParamX = 0
        var startParamY = 0
        var dragging = false

        target.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startParamX = params.x
                    startParamY = params.y
                    dragging = false
                    longPressFired = false
                    // Long-press skips the peek states and opens the chat
                    // straight away — the mock's tap flow is bubble →
                    // pill → card, this is the one-gesture shortcut.
                    val runnable = Runnable {
                        if (!dragging) {
                            longPressFired = true
                            openSession()
                        }
                    }
                    longPressRunnable = runnable
                    mainHandler.postDelayed(runnable, 450L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) cancelLongPress()
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && (abs(dx) > slopPx || abs(dy) > slopPx)) dragging = true
                    if (dragging) {
                        val dm = context.resources.displayMetrics
                        params.x = OverlayGeometry.clampX(
                            startParamX + dx.toInt(),
                            params.width,
                            dm.widthPixels,
                        )
                        params.y = OverlayGeometry.clampY(
                            startParamY + dy.toInt(),
                            params.height,
                            dm.heightPixels,
                        )
                        try {
                            windowManager.updateViewLayout(target, params)
                        } catch (e: Throwable) {
                            Log.w(TAG, "drag updateViewLayout failed: ${e.message}")
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress()
                    if (dragging) {
                        settleAfterDrag(params)
                    } else if (!longPressFired) {
                        onTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    /** Snap + collapse decision applied when the finger lifts after a drag. */
    private fun settleAfterDrag(params: WindowManager.LayoutParams) {
        val dm = context.resources.displayMetrics
        anchor = OverlayGeometry.snapEdge(params.x, params.width, dm.widthPixels, dm.density)
        backgroundRepo.setOverlayEdge(
            if (anchor == OverlayGeometry.Edge.RIGHT) {
                BackgroundSettingsRepository.EDGE_RIGHT
            } else {
                BackgroundSettingsRepository.EDGE_LEFT
            },
        )
        val collapse = OverlayGeometry.shouldCollapse(
            params.x,
            params.width,
            dm.widthPixels,
            dm.density,
        )
        val target = when {
            collapse -> Shape.BUBBLE
            shape == Shape.CARD -> Shape.CARD
            else -> Shape.PILL
        }
        if (target == shape) {
            // Already the right shape: just glide to the parked x.
            val toX = when (shape) {
                Shape.BUBBLE -> OverlayGeometry.bubbleX(dm.widthPixels, params.width, anchor, dm.density)
                Shape.PILL -> if (anchor == OverlayGeometry.Edge.LEFT) {
                    dp(OverlayGeometry.BUBBLE_EDGE_GAP_DP)
                } else {
                    // params.width is already the pill width here; deriving
                    // the right-edge x from the bubble width shoved the pill
                    // half off-screen.
                    (dm.widthPixels - params.width - dp(OverlayGeometry.BUBBLE_EDGE_GAP_DP))
                        .coerceAtLeast(0)
                }
                Shape.CARD -> OverlayGeometry.cardX(anchor, dm.widthPixels, params.width, dm.density)
            }
            animateXTo(params, toX)
            backgroundRepo.setOverlayPosition(params.x, params.y)
        } else {
            transitionTo(target, persistPosition = true)
        }
    }

    private fun animateXTo(params: WindowManager.LayoutParams, toX: Int) {
        val root = container ?: return
        val fromX = params.x
        if (fromX == toX) return
        sizeAnimator?.cancel()
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = OverlayGeometry.SNAP_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val t = anim.animatedFraction
                params.x = (fromX + (toX - fromX) * t).toInt()
                try {
                    windowManager.updateViewLayout(root, params)
                } catch (_: Throwable) {
                }
            }
            start()
        }
    }

    private fun onTap() {
        when (shape) {
            Shape.BUBBLE -> {
                transitionTo(Shape.PILL, persistPosition = false)
                return
            }
            Shape.PILL -> {
                transitionTo(Shape.CARD, persistPosition = false)
                return
            }
            Shape.CARD -> Unit
        }
        openSession()
    }

    private fun openSession() {
        try {
            val sid = pendingSessionId
            val launchIntent = Intent(context, Class.forName("com.openminis.app.MainActivity")).apply {
                if (!sid.isNullOrBlank()) data = Uri.parse("minis://session/$sid")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            context.startActivity(launchIntent)
        } catch (e: Throwable) {
            Log.w(TAG, "tap-to-foreground failed: ${e.message}")
        }
        onUserDismiss()
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun onUserDismiss() {
        try {
            onDismissByUser?.invoke()
        } catch (_: Throwable) {
        }
        hide()
    }

    // ------------------------------------------------------------ lifecycle

    fun onConfigurationChanged() {
        mainHandler.post {
            val root = container ?: return@post
            val params = layoutParams ?: return@post
            val dm = context.resources.displayMetrics
            if (shape != Shape.CARD) {
                val w = if (shape == Shape.BUBBLE) {
                    dp(OverlayGeometry.PILL_HEIGHT_DP)
                } else {
                    dp(OverlayGeometry.PILL_WIDTH_DP)
                }
                params.width = w
            }
            params.height = if (shape == Shape.CARD) {
                WindowManager.LayoutParams.WRAP_CONTENT
            } else {
                dp(OverlayGeometry.PILL_HEIGHT_DP)
            }
            params.x = when (shape) {
                Shape.BUBBLE -> OverlayGeometry.bubbleX(dm.widthPixels, params.width, anchor, dm.density)
                Shape.PILL -> OverlayGeometry.clampX(params.x, params.width, dm.widthPixels)
                Shape.CARD -> OverlayGeometry.cardX(anchor, dm.widthPixels, params.width, dm.density)
            }
            params.y = OverlayGeometry.clampY(params.y, params.height.coerceAtLeast(dp(1)), dm.heightPixels)
            try {
                windowManager.updateViewLayout(root, params)
                backgroundRepo.setOverlayPosition(params.x, params.y)
            } catch (e: Throwable) {
                Log.w(TAG, "onConfigurationChanged failed: ${e.message}")
            }
        }
    }

    private fun startRingAnimation() {
        val pillRing = ringView
        val bubble = bubbleRing
        if (ringAnimator == null) {
            ringAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 1100L
                repeatCount = ValueAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { anim ->
                    val deg = anim.animatedValue as Float
                    ringView?.rotation = deg
                    bubbleRing?.rotation = deg
                }
                start()
            }
        }
        pillRing?.visibility = View.VISIBLE
        bubble?.visibility = View.VISIBLE
    }

    private fun stopRingAnimation() {
        ringAnimator?.cancel()
        ringAnimator = null
        ringView?.visibility = View.GONE
        bubbleRing?.visibility = View.GONE
    }

    // ---------------------------------------------------------------- utils

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun dpFloat(value: Float): Float = value * context.resources.displayMetrics.density

    private fun toolDisplayLabel(toolName: String?): String = when (toolName) {
        null -> context.getString(R.string.overlay_label_default)
        "shell_execute" -> context.getString(R.string.overlay_tool_shell)
        "file_read", "file_write", "file_edit", "apply_patch" ->
            context.getString(R.string.overlay_tool_files)
        "browser_use" -> context.getString(R.string.overlay_tool_browser)
        "read_image" -> context.getString(R.string.overlay_tool_image)
        "memory_write", "memory_get" -> context.getString(R.string.overlay_tool_memory)
        "web_search", "net_find" -> context.getString(R.string.overlay_tool_search)
        else -> toolName
    }

    /**
     * Thin ring segment used both inside the pill badge and around the
     * collapsed bubble. Drawing a 180° arc and rotating the View keeps
     * the animation off the CPU (no per-frame path rebuild).
     */
    private class RotatingRingView(
        context: Context,
        private val strokeWidthPx: Float,
        ringColor: Int,
    ) : View(context) {
        var ringColor: Int = ringColor
            set(value) {
                field = value
                paint.color = value
                invalidate()
            }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = ringColor
            strokeWidth = strokeWidthPx
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val inset = strokeWidthPx / 2f
            rect.set(inset, inset, width - inset, height - inset)
            canvas.drawArc(rect, -90f, 200f, false, paint)
        }
    }

    private class CloseGlyphView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = (w * 0.16f).coerceAtLeast(2f)
            paint.color = if (isNightCompat()) {
                Color.argb(190, 147, 168, 172)
            } else {
                Color.argb(170, 85, 104, 109)
            }
            path.reset()
            path.moveTo(w * 0.2f, h * 0.2f)
            path.lineTo(w * 0.8f, h * 0.8f)
            path.moveTo(w * 0.8f, h * 0.2f)
            path.lineTo(w * 0.2f, h * 0.8f)
            canvas.drawPath(path, paint)
        }

        private fun isNightCompat(): Boolean {
            val mode = resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
    }
}
