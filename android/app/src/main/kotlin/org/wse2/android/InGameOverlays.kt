package org.wse2.android

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import org.wse2.android.launcher.MenuSelectionMode
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Minimalistic Iron & Gold in-game overlays for `:recomp` (`RecompGameActivity`).
 * Pure Android Views with zero Compose initialization to keep `:recomp` memory lean.
 */
internal class InGameStyle(private val ctx: Context) {
    val bgCard = 0xEC131519.toInt()
    val bgSurface = 0xFF1A1D24.toInt()
    val bgChip = 0xFF222630.toInt()
    val bgGoldTint = 0x2EC8A45D.toInt()
    val gold = 0xFFC8A45D.toInt()
    val goldText = 0xFFE8D4A6.toInt()
    val onGold = 0xFF141518.toInt()
    val textPrimary = 0xFFF2ECE2.toInt()
    val textMuted = 0xFF9C968B.toInt()
    val border = 0xFF2E333E.toInt()
    val dangerBg = 0x2EE05A5A.toInt()
    val dangerBorder = 0x7AE05A5A.toInt()
    val dangerText = 0xFFF09090.toInt()

    val cinzel: Typeface = loadFont(R.font.cinzel, Typeface.SERIF)
    val manrope: Typeface = loadFont(R.font.manrope_medium, Typeface.SANS_SERIF)
    val manropeBold: Typeface = loadFont(R.font.manrope_semibold, Typeface.DEFAULT_BOLD)

    private fun loadFont(resId: Int, fallback: Typeface): Typeface = try {
        ctx.resources.getFont(resId)
    } catch (_: Throwable) {
        fallback
    }

    fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun cutoutMargins(insets: WindowInsets?): Rect {
        val cutout = insets?.displayCutout ?: return Rect()
        return Rect(
            cutout.safeInsetLeft,
            cutout.safeInsetTop,
            cutout.safeInsetRight,
            cutout.safeInsetBottom
        )
    }

    fun rounded(fill: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0) {
                setStroke(dp(strokeDp).coerceAtLeast(1), strokeColor)
            }
        }

    fun label(
        text: String,
        sp: Float = 13f,
        color: Int = textPrimary,
        font: Typeface = manrope
    ): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = font
    }

    fun pillButton(
        text: String,
        primary: Boolean = false,
        danger: Boolean = false,
        sp: Float = 12f,
        padH: Int = 12,
        padV: Int = 8,
        onClick: () -> Unit
    ): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = manropeBold
        gravity = Gravity.CENTER
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
        when {
            primary -> {
                setTextColor(onGold)
                background = rounded(gold, 10)
            }
            danger -> {
                setTextColor(dangerText)
                background = rounded(dangerBg, 10, dangerBorder)
            }
            else -> {
                setTextColor(textPrimary)
                background = rounded(bgChip, 10, border)
            }
        }
        setOnClickListener { onClick() }
    }

    fun switchRow(
        title: String,
        subtitle: String? = null,
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ): View {
        var checked = initial
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(label(title, 13f, textPrimary, manropeBold))
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(label(subtitle, 11f, textMuted, manrope))
        }
        row.addView(
            textCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        )

        val trackW = dp(40)
        val trackH = dp(22)
        val thumbSz = dp(16)
        val thumbPad = dp(3)
        val track = FrameLayout(ctx)
        val thumb = View(ctx)
        track.addView(thumb, FrameLayout.LayoutParams(thumbSz, thumbSz, Gravity.CENTER_VERTICAL))

        fun render() {
            track.background = rounded(if (checked) gold else bgChip, 12, if (checked) gold else border)
            thumb.background = rounded(if (checked) onGold else textMuted, 8)
            val lp = thumb.layoutParams as FrameLayout.LayoutParams
            lp.marginStart = if (checked) trackW - thumbSz - thumbPad else thumbPad
            thumb.layoutParams = lp
        }
        render()
        row.addView(track, LinearLayout.LayoutParams(trackW, trackH))
        row.setOnClickListener {
            checked = !checked
            render()
            onToggle(checked)
        }
        return row
    }

    fun sliderRow(
        title: String,
        minVal: Int,
        maxVal: Int,
        initialVal: Int,
        suffix: String = "%",
        onTrackingChanged: ((Boolean) -> Unit)? = null,
        onChange: (Int) -> Unit
    ): View {
        val cur = initialVal.coerceIn(minVal, maxVal)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = label(title, 13f, textPrimary, manropeBold)
        val valTv = label("$cur$suffix", 12f, goldText, manropeBold)
        header.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(valTv)
        col.addView(header)

        val bgTrack = rounded(bgChip, 4)
        val progTrack = ClipDrawable(rounded(gold, 4), Gravity.START, ClipDrawable.HORIZONTAL)
        val progressLayer = LayerDrawable(arrayOf(bgTrack, progTrack)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
        val thumbDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(dp(15), dp(15))
            setColor(gold)
            setStroke(dp(2), bgCard)
        }

        val seek = SeekBar(ctx).apply {
            max = (maxVal - minVal).coerceAtLeast(1)
            progress = (cur - minVal).coerceIn(0, max)
            progressDrawable = progressLayer
            thumb = thumbDrawable
            splitTrack = false
            setPadding(dp(8), dp(8), dp(8), dp(4))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val actual = minVal + p
                    valTv.text = "$actual$suffix"
                    onChange(actual)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    onTrackingChanged?.invoke(true)
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    onTrackingChanged?.invoke(false)
                }
            })
        }
        col.addView(
            seek,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(32))
        )
        return col
    }

    fun chipGroup(
        title: String,
        options: List<String>,
        selectedIndex: Int,
        valueReadout: ((Int) -> String)? = null,
        onSelected: (Int) -> Unit
    ): View {
        var cur = selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        header.addView(
            label(title, 13f, textPrimary, manropeBold),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val readoutTv = if (valueReadout != null) {
            label(valueReadout(cur), 12f, goldText, manropeBold).also { header.addView(it) }
        } else {
            null
        }
        col.addView(header)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val views = ArrayList<TextView>(options.size)
        fun refresh() {
            readoutTv?.text = valueReadout?.invoke(cur).orEmpty()
            views.forEachIndexed { idx, tv ->
                val sel = idx == cur
                tv.setTextColor(if (sel) goldText else textMuted)
                tv.typeface = if (sel) manropeBold else manrope
                tv.background = rounded(
                    fill = if (sel) bgGoldTint else bgSurface,
                    radiusDp = 8,
                    strokeColor = if (sel) gold else border
                )
            }
        }
        options.forEachIndexed { idx, opt ->
            val tv = TextView(ctx).apply {
                text = opt
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    if (cur != idx) {
                        cur = idx
                        refresh()
                        onSelected(idx)
                    }
                }
            }
            views.add(tv)
            row.addView(
                tv,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(5)
                }
            )
        }
        refresh()
        col.addView(row)
        return col
    }

    fun divider(): View = View(ctx).apply {
        setBackgroundColor(border)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        }
    }
}

/**
 * Hydrogen-inspired minimalistic right-docked Quick Options glass card.
 */
internal class QuickOptionsOverlay(
    private val activity: Activity,
    private val parent: FrameLayout,
    private val moduleName: String,
    private val telemetryText: String,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        var pictureTargetFps: Int
        var pictureSharpen: Boolean
        var pictureFxaa: Boolean
        var showTouchControls: Boolean
        var forceCursorMode: Boolean
        var aimHold: Boolean
        var gyroEnabled: Boolean
        var touchOpacity: Float
        var buttonScale: Float
        var lookSensitivity: Float
        var showButtonLabels: Boolean
        var reduceMapButtonsToGestures: Boolean
        var tradeCtrlMode: Int
        var menuSelectionMode: Int
        var gamepadSensitivity: Float
        var soundVolume: Float
        var hapticsEnabled: Boolean
        var hapticWhenHit: Boolean
        var hapticWhenDealing: Boolean
        var hapticStrength: Int
        var showFpsOverlay: Boolean
        var fpsPillCompact: Boolean

        fun onGraphicsChanged()
        fun onControlsChanged()
        fun onForceCursorModeChanged(enabled: Boolean)
        fun onFpsOverlayChanged(show: Boolean)
        fun onFpsCompactChanged(compact: Boolean)
        fun onResetFpsPillPosition()
        fun onOpenKeyboard()
        fun onOpenControlsEditor()
        fun onEnterLayoutEdit()
        fun onSendEscape()
        fun onSendQuickSave()
        fun onExitGame()
        fun onDismissed()
    }

    private val s = InGameStyle(activity)
    private val handler = Handler(Looper.getMainLooper())
    private var rootView: FrameLayout? = null
    private var confirmExitPending = false
    private var resetExitRunnable: Runnable? = null

    val isShowing: Boolean get() = rootView != null

    fun show() {
        if (rootView != null) return
        val scrim = FrameLayout(activity).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismiss() }
        }

        val screenW = activity.resources.displayMetrics.widthPixels
        val maxCardW = (screenW - s.dp(24)).coerceAtLeast(s.dp(220))
        val cardW = min(s.dp(400), (screenW * 0.44f).roundToInt())
            .coerceAtLeast(s.dp(300))
            .coerceAtMost(maxCardW)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = s.rounded(s.bgCard, 16, s.border)
            setPadding(s.dp(16), s.dp(14), s.dp(16), s.dp(12))
            isClickable = true // Prevent tap-through to scrim
        }

        fun setGhosting(ghost: Boolean) {
            card.animate().alpha(if (ghost) 0.16f else 1.0f).setDuration(110L).start()
            scrim.setBackgroundColor(if (ghost) Color.TRANSPARENT else 0x66000000)
        }

        // 1. Header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleCol.addView(s.label(moduleName.uppercase(), 16f, s.textPrimary, s.cinzel))
        if (telemetryText.isNotBlank()) {
            titleCol.addView(s.label(telemetryText, 11f, s.textMuted, s.manrope))
        }
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = s.pillButton("✕", sp = 13f, padH = 10, padV = 6) { dismiss() }
        header.addView(closeBtn)
        card.addView(header)

        // 2. Top 4 minimal action tiles: Resume, Keyboard, Edit HUD, Exit (2-tap confirm)
        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, s.dp(10), 0, s.dp(10))
        }
        val resumeBtn = s.pillButton(activity.getString(R.string.overlay_action_resume), primary = true, sp = 12f, padH = 6, padV = 9) { dismiss() }
        val kbdBtn = s.pillButton(activity.getString(R.string.overlay_action_keyboard), sp = 12f, padH = 6, padV = 9) {
            dismiss(notifyDismissed = false)
            callbacks.onOpenKeyboard()
        }
        val hudBtn = s.pillButton(activity.getString(R.string.overlay_action_edit_hud), sp = 12f, padH = 6, padV = 9) {
            dismiss(notifyDismissed = false)
            callbacks.onEnterLayoutEdit()
        }
        lateinit var exitBtn: TextView
        exitBtn = s.pillButton(activity.getString(R.string.overlay_action_exit), danger = true, sp = 12f, padH = 6, padV = 9) {
            if (confirmExitPending) {
                resetExitRunnable?.let { handler.removeCallbacks(it) }
                resetExitRunnable = null
                confirmExitPending = false
                dismiss(notifyDismissed = false)
                callbacks.onExitGame()
            } else {
                confirmExitPending = true
                exitBtn.text = activity.getString(R.string.overlay_action_confirm_exit)
                resetExitRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable {
                    confirmExitPending = false
                    exitBtn.text = activity.getString(R.string.overlay_action_exit)
                }
                resetExitRunnable = r
                handler.postDelayed(r, 3000L)
            }
        }
        listOf(resumeBtn, kbdBtn, hudBtn, exitBtn).forEachIndexed { idx, btn ->
            actionRow.addView(
                btn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = s.dp(6)
                }
            )
        }
        card.addView(actionRow)

        // 3. Minimal 4-tab bar: Picture, Controls, Audio, Session
        val tabNames = listOf(
            activity.getString(R.string.overlay_tab_picture),
            activity.getString(R.string.overlay_tab_controls),
            activity.getString(R.string.overlay_tab_audio),
            activity.getString(R.string.overlay_tab_session)
        )
        val tabBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = s.rounded(s.bgSurface, 10, s.border)
            setPadding(s.dp(3), s.dp(3), s.dp(3), s.dp(3))
        }
        val tabViews = ArrayList<TextView>(tabNames.size)
        val contentHost = FrameLayout(activity)

        fun buildPictureTab(): View = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val fpsValues = intArrayOf(30, 60, 90, 120)
            val fpsIdx = fpsValues.indexOf(callbacks.pictureTargetFps).let { if (it < 0) 1 else it }
            addView(
                s.chipGroup(
                    title = activity.getString(R.string.overlay_target_fps),
                    options = listOf("30", "60", "90", "120"),
                    selectedIndex = fpsIdx,
                    valueReadout = { idx -> activity.getString(R.string.common_fps_upper_value, fpsValues[idx]) }
                ) { idx ->
                    callbacks.pictureTargetFps = fpsValues[idx]
                    callbacks.onGraphicsChanged()
                }
            )
            addView(s.divider())
            addView(
                s.switchRow(
                    title = activity.getString(R.string.settings_sharpen_title),
                    subtitle = activity.getString(R.string.settings_sharpen_supporting),
                    initial = callbacks.pictureSharpen
                ) {
                    callbacks.pictureSharpen = it
                    callbacks.onGraphicsChanged()
                }
            )
            addView(
                s.switchRow(
                    title = activity.getString(R.string.settings_fxaa_title),
                    subtitle = activity.getString(R.string.overlay_fxaa_subtitle),
                    initial = callbacks.pictureFxaa
                ) {
                    callbacks.pictureFxaa = it
                    callbacks.onGraphicsChanged()
                }
            )
        }

        fun buildControlsTab(): View = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                s.pillButton(activity.getString(R.string.home_controls_editor), primary = true, sp = 12f, padH = 10, padV = 8) {
                    dismiss(notifyDismissed = false)
                    callbacks.onOpenControlsEditor()
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = s.dp(6)
                }
            )
            addView(
                s.switchRow(activity.getString(R.string.overlay_show_touch_controls), initial = callbacks.showTouchControls) {
                    callbacks.showTouchControls = it
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.switchRow(
                    title = activity.getString(R.string.overlay_force_cursor_mode),
                    subtitle = activity.getString(R.string.overlay_force_cursor_mode_sub),
                    initial = callbacks.forceCursorMode
                ) {
                    callbacks.forceCursorMode = it
                    callbacks.onForceCursorModeChanged(it)
                }
            )
            addView(
                s.switchRow(activity.getString(R.string.controls_show_button_names), initial = callbacks.showButtonLabels) {
                    callbacks.showButtonLabels = it
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.switchRow(activity.getString(R.string.overlay_hold_to_zoom), initial = callbacks.aimHold) {
                    callbacks.aimHold = it
                    callbacks.onControlsChanged()
                }
            )
            addView(s.divider())
            val menuFormatLabels = listOf(
                activity.getString(R.string.settings_menu_format_panel),
                activity.getString(R.string.settings_menu_format_preview),
                activity.getString(R.string.settings_menu_format_radial),
                activity.getString(R.string.settings_menu_format_direct)
            )
            val menuFormatIdx = MenuSelectionMode.UI_ORDER
                .indexOf(MenuSelectionMode.clamp(callbacks.menuSelectionMode))
                .coerceAtLeast(0)
            addView(
                s.chipGroup(
                    title = activity.getString(R.string.settings_menu_format_title),
                    options = menuFormatLabels,
                    selectedIndex = menuFormatIdx,
                    valueReadout = { idx -> menuFormatLabels[idx] }
                ) { idx ->
                    callbacks.menuSelectionMode = MenuSelectionMode.UI_ORDER[idx]
                    callbacks.onControlsChanged()
                }
            )
            addView(s.divider())
            addView(
                s.sliderRow(
                    title = activity.getString(R.string.controls_touch_opacity),
                    minVal = 20,
                    maxVal = 100,
                    initialVal = (callbacks.touchOpacity * 100f).roundToInt(),
                    onTrackingChanged = ::setGhosting
                ) {
                    callbacks.touchOpacity = (it / 100f).coerceIn(0.2f, 1.0f)
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.sliderRow(
                    title = activity.getString(R.string.overlay_button_size),
                    minVal = 70,
                    maxVal = 145,
                    initialVal = (callbacks.buttonScale * 100f).roundToInt(),
                    onTrackingChanged = ::setGhosting
                ) {
                    callbacks.buttonScale = (it / 100f).coerceIn(0.7f, 1.45f)
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.sliderRow(
                    title = activity.getString(R.string.overlay_look_speed),
                    minVal = 25,
                    maxVal = 200,
                    initialVal = (callbacks.lookSensitivity * 100f).roundToInt()
                ) {
                    callbacks.lookSensitivity = (it / 100f).coerceIn(0.25f, 2.0f)
                    callbacks.onControlsChanged()
                }
            )
            addView(s.divider())
            // Progressive disclosure: keep quick drawer clean; expand extra gestures, Ctrl mode & controller on tap.
            val moreBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            lateinit var moreBtn: TextView
            moreBtn = s.pillButton(activity.getString(R.string.overlay_more_controls), sp = 11.5f, padH = 10, padV = 7) {
                val show = moreBox.visibility != View.VISIBLE
                moreBox.visibility = if (show) View.VISIBLE else View.GONE
                moreBtn.text = activity.getString(
                    if (show) R.string.overlay_hide_extra_controls else R.string.overlay_more_controls
                )
            }
            addView(
                moreBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = s.dp(6)
                    bottomMargin = s.dp(4)
                }
            )
            moreBox.addView(
                s.switchRow(
                    title = activity.getString(R.string.overlay_map_gestures_title),
                    subtitle = activity.getString(R.string.overlay_map_gestures_subtitle),
                    initial = callbacks.reduceMapButtonsToGestures
                ) {
                    callbacks.reduceMapButtonsToGestures = it
                    callbacks.onControlsChanged()
                }
            )
            val ctrlLabels = listOf(
                activity.getString(R.string.overlay_inventory_ctrl_toggle),
                activity.getString(R.string.overlay_inventory_ctrl_hold),
                activity.getString(R.string.overlay_inventory_ctrl_none)
            )
            moreBox.addView(
                s.chipGroup(
                    title = activity.getString(R.string.overlay_inventory_ctrl_title),
                    options = ctrlLabels,
                    selectedIndex = callbacks.tradeCtrlMode.coerceIn(0, 2),
                    valueReadout = { idx -> ctrlLabels[idx] }
                ) { idx ->
                    callbacks.tradeCtrlMode = idx
                    callbacks.onControlsChanged()
                }
            )
            moreBox.addView(
                s.switchRow(activity.getString(R.string.overlay_gyro_zoom), initial = callbacks.gyroEnabled) {
                    callbacks.gyroEnabled = it
                    callbacks.onControlsChanged()
                }
            )
            moreBox.addView(
                s.sliderRow(
                    title = activity.getString(R.string.overlay_controller_sensitivity),
                    minVal = 25,
                    maxVal = 250,
                    initialVal = (callbacks.gamepadSensitivity * 100f).roundToInt()
                ) {
                    callbacks.gamepadSensitivity = (it / 100f).coerceIn(0.25f, 2.5f)
                    callbacks.onControlsChanged()
                }
            )
            addView(moreBox)
        }

        fun buildAudioTab(): View = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                s.sliderRow(
                    title = activity.getString(R.string.overlay_sound_volume),
                    minVal = 0,
                    maxVal = 100,
                    initialVal = (callbacks.soundVolume * 100f).roundToInt()
                ) {
                    callbacks.soundVolume = (it / 100f).coerceIn(0.0f, 1.0f)
                    callbacks.onControlsChanged()
                }
            )
            addView(s.divider())
            addView(
                s.switchRow(activity.getString(R.string.overlay_vibrate_on_hits), initial = callbacks.hapticsEnabled) {
                    callbacks.hapticsEnabled = it
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.switchRow(activity.getString(R.string.overlay_vibrate_when_hit), initial = callbacks.hapticWhenHit) {
                    callbacks.hapticWhenHit = it
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.switchRow(activity.getString(R.string.overlay_vibrate_when_dealing), initial = callbacks.hapticWhenDealing) {
                    callbacks.hapticWhenDealing = it
                    callbacks.onControlsChanged()
                }
            )
            addView(
                s.sliderRow(
                    title = activity.getString(R.string.overlay_vibration_strength),
                    minVal = 10,
                    maxVal = 100,
                    initialVal = callbacks.hapticStrength
                ) {
                    callbacks.hapticStrength = it.coerceIn(10, 100)
                    callbacks.onControlsChanged()
                }
            )
        }

        fun buildSessionTab(): View = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val shortcutRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, s.dp(6), 0, s.dp(8))
            }
            val escBtn = s.pillButton(activity.getString(R.string.overlay_game_menu_esc), sp = 12f, padH = 8, padV = 10) {
                dismiss()
                callbacks.onSendEscape()
            }
            val f12Btn = s.pillButton(activity.getString(R.string.overlay_quick_save_f12), sp = 12f, padH = 8, padV = 10) {
                dismiss()
                callbacks.onSendQuickSave()
            }
            shortcutRow.addView(escBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            shortcutRow.addView(
                f12Btn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = s.dp(8)
                }
            )
            addView(shortcutRow)
            addView(s.divider())
            addView(
                s.switchRow(
                    title = activity.getString(R.string.overlay_show_fps_stats),
                    subtitle = activity.getString(R.string.overlay_show_fps_stats_subtitle),
                    initial = callbacks.showFpsOverlay
                ) {
                    callbacks.showFpsOverlay = it
                    callbacks.onFpsOverlayChanged(it)
                }
            )
            addView(
                s.switchRow(
                    title = activity.getString(R.string.overlay_compact_fps_badge),
                    subtitle = activity.getString(R.string.overlay_compact_fps_badge_subtitle),
                    initial = callbacks.fpsPillCompact
                ) {
                    callbacks.fpsPillCompact = it
                    callbacks.onFpsCompactChanged(it)
                }
            )
            addView(
                s.pillButton(activity.getString(R.string.overlay_reset_fps_position), sp = 11.5f, padH = 10, padV = 7) {
                    callbacks.onResetFpsPillPosition()
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = s.dp(6)
                }
            )
            addView(
                s.label(activity.getString(R.string.overlay_session_tip), 11f, s.textMuted, s.manrope).apply {
                    setPadding(0, s.dp(10), 0, 0)
                }
            )
        }

        fun selectTab(idx: Int) {
            tabViews.forEachIndexed { i, tv ->
                val sel = i == idx
                tv.setTextColor(if (sel) s.goldText else s.textMuted)
                tv.typeface = if (sel) s.manropeBold else s.manrope
                tv.background = if (sel) s.rounded(s.bgGoldTint, 8, s.gold) else null
            }
            contentHost.removeAllViews()
            val page = when (idx) {
                0 -> buildPictureTab()
                1 -> buildControlsTab()
                2 -> buildAudioTab()
                else -> buildSessionTab()
            }
            contentHost.addView(page)
        }

        tabNames.forEachIndexed { idx, name ->
            val tv = TextView(activity).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(s.dp(4), s.dp(7), s.dp(4), s.dp(7))
                setOnClickListener { selectTab(idx) }
            }
            tabViews.add(tv)
            tabBar.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        card.addView(tabBar)

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(
                contentHost,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        card.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = s.dp(8)
            }
        )

        card.addView(
            s.label(activity.getString(R.string.overlay_footer_saved, moduleName), 11f, s.textMuted, s.manrope).apply {
                gravity = Gravity.CENTER
                setPadding(0, s.dp(6), 0, 0)
            }
        )

        selectTab(0)

        val baseMargin = s.dp(12)
        val cardLp = FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END).apply {
            setMargins(baseMargin, baseMargin, baseMargin, baseMargin)
        }
        scrim.addView(card, cardLp)
        scrim.setOnApplyWindowInsetsListener { _, insets ->
            val cut = s.cutoutMargins(insets)
            cardLp.topMargin = baseMargin + cut.top
            cardLp.bottomMargin = baseMargin + cut.bottom
            cardLp.marginEnd = baseMargin + cut.right
            cardLp.marginStart = baseMargin + cut.left
            card.layoutParams = cardLp
            insets
        }
        parent.addView(
            scrim,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        scrim.requestApplyInsets()
        rootView = scrim
        // Controller: a gold outline shows the selected row; start on the first one.
        val outline = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(s.dp(2), s.gold)
            cornerRadius = s.dp(8).toFloat()
        }
        val listener = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
            if (old != null && old.foreground === outline) old.foreground = null
            if (new != null && new !== parent && isInside(new, scrim)) new.foreground = outline
        }
        focusListener = listener
        scrim.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
        if (org.wse2.android.launcher.ui.isControllerConnected()) card.requestFocus()
    }

    private var focusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null

    private fun isInside(v: View, root: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === root) return true
            p = p.parent
        }
        return false
    }

    fun dismiss(notifyDismissed: Boolean = true) {
        handler.removeCallbacksAndMessages(null)
        confirmExitPending = false
        val v = rootView ?: return
        rootView = null
        focusListener?.let {
            val vto = v.viewTreeObserver
            if (vto.isAlive) vto.removeOnGlobalFocusChangeListener(it)
        }
        focusListener = null
        v.findFocus()?.foreground = null
        parent.removeView(v)
        if (notifyDismissed) {
            callbacks.onDismissed()
        }
    }
}

/**
 * Custom EditText with an InputConnectionWrapper + zero-width sentinel strategy so Android
 * system keyboards (Samsung Keyboard, Gboard, Yandex, SwiftKey) deliver reliable single-tap and
 * hold-to-repeat Backspace even when deleting pre-existing text inside Warband's text boxes,
 * without double-deleting or breaking Cyrillic/English IME composition.
 */
internal class GameImeEditText(context: Context) : EditText(context) {
    // Configured after super(context) returns because TextView.<init> calls onSelectionChanged()
    // before subclass constructor properties are initialized.
    var isLiveMode: (() -> Boolean)? = null
    var sentinelChar: Char = '\u200B'
    var getBackspaceCount: (() -> Int)? = null
    var onUnbufferedBackspace: ((count: Int) -> Unit)? = null
    var onCommitEnter: (() -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        val liveCheck = isLiveMode ?: return
        if (!liveCheck()) return
        val ed = text ?: return
        if (ed.isNotEmpty() && ed[0] == sentinelChar && selStart == 0 && selEnd == 0) {
            setSelection(1)
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (isLiveMode?.invoke() == true && text != null) {
                    val raw = text.toString()
                    if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
                        val clean = raw.replace("\r", "").replace("\n", "")
                        if (clean.isNotEmpty()) {
                            super.commitText(clean, newCursorPosition)
                        }
                        onCommitEnter?.invoke()
                        return true
                    }
                }
                return super.commitText(text, newCursorPosition)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (isLiveMode?.invoke() != true || beforeLength <= 0) {
                    return super.deleteSurroundingText(beforeLength, afterLength)
                }
                val beforeDeletes = getBackspaceCount?.invoke() ?: 0
                val handled = super.deleteSurroundingText(beforeLength, afterLength)
                val emitted = ((getBackspaceCount?.invoke() ?: beforeDeletes) - beforeDeletes).coerceAtLeast(0)
                val remaining = (beforeLength - emitted).coerceAtLeast(0)
                if (remaining > 0) {
                    onUnbufferedBackspace?.invoke(remaining)
                    return true
                }
                return handled
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (isLiveMode?.invoke() != true || beforeLength <= 0) {
                    return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                }
                val beforeDeletes = getBackspaceCount?.invoke() ?: 0
                val handled = super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                val emitted = ((getBackspaceCount?.invoke() ?: beforeDeletes) - beforeDeletes).coerceAtLeast(0)
                val remaining = (beforeLength - emitted).coerceAtLeast(0)
                if (remaining > 0) {
                    onUnbufferedBackspace?.invoke(remaining)
                    return true
                }
                return handled
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (isLiveMode?.invoke() == true) {
                    if (event.keyCode == KeyEvent.KEYCODE_DEL) {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            val beforeDeletes = getBackspaceCount?.invoke() ?: 0
                            val handled = super.sendKeyEvent(event)
                            val emitted = ((getBackspaceCount?.invoke() ?: beforeDeletes) - beforeDeletes).coerceAtLeast(0)
                            if (emitted == 0) {
                                onUnbufferedBackspace?.invoke(1)
                            }
                            return handled || true
                        }
                        if (event.action == KeyEvent.ACTION_UP) {
                            return true
                        }
                    } else if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            onCommitEnter?.invoke()
                            return true
                        }
                        if (event.action == KeyEvent.ACTION_UP) {
                            return true
                        }
                    }
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isLiveMode?.invoke() == true) {
            if (event.keyCode == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN) {
                val beforeDeletes = getBackspaceCount?.invoke() ?: 0
                val handled = super.dispatchKeyEvent(event)
                val emitted = ((getBackspaceCount?.invoke() ?: beforeDeletes) - beforeDeletes).coerceAtLeast(0)
                if (emitted == 0) {
                    onUnbufferedBackspace?.invoke(1)
                }
                return handled || true
            }
            if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    onCommitEnter?.invoke()
                    return true
                }
                if (event.action == KeyEvent.ACTION_UP) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * Streamlined IME-docked floating input bar.
 * Shows a single compact typing row by default (maximizing visible game screen over the soft
 * keyboard) with native system Backspace support and an optional collapsible PC keys drawer.
 */
internal class InGameKeyboardOverlay(
    private val activity: Activity,
    private val parent: FrameLayout,
    private val onText: (String) -> Unit,
    private val onKeyPulse: (dik: Int, vk: Int, ctrl: Boolean, alt: Boolean) -> Unit,
    private val onDismissed: () -> Unit
) {
    companion object {
        private const val SENTINEL_CHAR = '\u200B'
        private const val SENTINEL_STR = "\u200B"
    }

    private val s = InGameStyle(activity)
    private val handler = Handler(Looper.getMainLooper())
    private var rootView: FrameLayout? = null
    private var editText: GameImeEditText? = null
    private var globalLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var liveMode = true
    private var pcKeysExpanded = false
    private var stickyCtrl = false
    private var stickyAlt = false
    private var ignoreWatcher = false
    private var hadSentinelBeforeEdit = true
    private var lastLiveVisible = ""
    private var watcherDeleteCounter = 0

    val isShowing: Boolean get() = rootView != null
    internal val inputViewForTest: GameImeEditText? get() = editText

    fun show() {
        if (rootView != null) return
        liveMode = true
        pcKeysExpanded = false
        stickyCtrl = false
        stickyAlt = false
        lastLiveVisible = ""
        watcherDeleteCounter = 0

        val overlay = FrameLayout(activity).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            setOnClickListener { dismiss() }
        }

        val dock = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(s.bgCard)
                setStroke(s.dp(1), s.border)
            }
            setPadding(s.dp(8), s.dp(6), s.dp(8), s.dp(6))
            isClickable = true
        }

        // Collapsible F1-F12 row (hidden until user opens PC keys -> F1-12)
        val fnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, 0, 0, s.dp(5))
        }
        val fDiks = intArrayOf(0x3B, 0x3C, 0x3D, 0x3E, 0x3F, 0x40, 0x41, 0x42, 0x43, 0x44, 0x57, 0x58)
        for (i in 0 until 12) {
            val fNum = i + 1
            val btn = s.pillButton("F$fNum", sp = 11f, padH = 4, padV = 5) {
                sendKey(fDiks[i], 0x70 + i)
            }
            fnRow.addView(
                btn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = s.dp(4)
                }
            )
        }
        dock.addView(fnRow)

        // Collapsible PC Keys & Utilities Drawer (hidden by default to keep the input bar sleek)
        val rail = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, s.dp(6))
        }
        val railScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(rail)
        }

        lateinit var ctrlBtn: TextView
        lateinit var altBtn: TextView
        lateinit var modeBtn: TextView
        lateinit var pcToggleBtn: TextView
        lateinit var hintView: TextView
        lateinit var input: GameImeEditText

        fun updateHintVisibility() {
            val raw = input.text?.toString().orEmpty()
            val visible = if (liveMode) raw.replace(SENTINEL_STR, "") else raw
            hintView.text = activity.getString(if (liveMode) R.string.kbd_hint_simple else R.string.kbd_hint_draft)
            hintView.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        }

        fun resetLiveBuffer() {
            ignoreWatcher = true
            input.text?.let { BaseInputConnection.removeComposingSpans(it) }
            input.setText(SENTINEL_STR)
            input.setSelection(1)
            lastLiveVisible = ""
            ignoreWatcher = false
            updateHintVisibility()
        }

        fun refreshToggles() {
            ctrlBtn.setTextColor(if (stickyCtrl) s.goldText else s.textPrimary)
            ctrlBtn.background = s.rounded(
                if (stickyCtrl) s.bgGoldTint else s.bgChip, 8, if (stickyCtrl) s.gold else s.border
            )
            altBtn.setTextColor(if (stickyAlt) s.goldText else s.textPrimary)
            altBtn.background = s.rounded(
                if (stickyAlt) s.bgGoldTint else s.bgChip, 8, if (stickyAlt) s.gold else s.border
            )
            modeBtn.text = activity.getString(if (liveMode) R.string.kbd_mode_live else R.string.kbd_mode_draft)
            modeBtn.setTextColor(if (!liveMode) s.goldText else s.textPrimary)
            modeBtn.background = s.rounded(
                if (!liveMode) s.bgGoldTint else s.bgChip, 8, if (!liveMode) s.gold else s.border
            )
            val pcActive = pcKeysExpanded || stickyCtrl || stickyAlt || !liveMode
            pcToggleBtn.setTextColor(if (pcActive) s.goldText else s.textPrimary)
            pcToggleBtn.background = s.rounded(
                if (pcActive) s.bgGoldTint else s.bgChip, 10, if (pcActive) s.gold else s.border
            )
        }

        fun commitEnter() {
            if (liveMode) {
                onText("\n")
                resetLiveBuffer()
            } else {
                val txt = input.text?.toString().orEmpty().replace(SENTINEL_STR, "")
                if (txt.isNotEmpty()) {
                    onText(txt)
                }
                onText("\n")
                ignoreWatcher = true
                input.setText("")
                ignoreWatcher = false
                updateHintVisibility()
            }
        }

        fun addRailKey(label: String, onTap: () -> Unit): TextView {
            val tv = s.pillButton(label, sp = 11.5f, padH = 9, padV = 5, onClick = onTap)
            rail.addView(
                tv,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = s.dp(5)
                }
            )
            return tv
        }

        addRailKey(activity.getString(R.string.kbd_paste)) {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val primary = cm?.primaryClip
            val clip = if (primary != null && primary.itemCount > 0) {
                primary.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
            } else {
                ""
            }
            if (clip.isNotEmpty()) {
                if (liveMode) {
                    onText(clip)
                } else {
                    input.append(clip)
                    updateHintVisibility()
                }
            }
        }
        modeBtn = addRailKey(activity.getString(R.string.kbd_mode_live)) {
            liveMode = !liveMode
            if (liveMode) {
                resetLiveBuffer()
            } else {
                val currentVisible = input.text?.toString().orEmpty().replace(SENTINEL_STR, "")
                ignoreWatcher = true
                input.setText(currentVisible)
                input.setSelection(currentVisible.length)
                lastLiveVisible = ""
                ignoreWatcher = false
                updateHintVisibility()
            }
            refreshToggles()
        }
        addRailKey("Esc") { sendKey(0x01, 0x1B); refreshToggles() }
        addRailKey("Tab") { sendKey(0x0F, 0x09); refreshToggles() }
        addRailKey("~") { sendKey(0x29, 0xC0); refreshToggles() }
        addRailKey("↑") { sendKey(0xC8, 0x26); refreshToggles() }
        addRailKey("↓") { sendKey(0xD0, 0x28); refreshToggles() }
        addRailKey("←") { sendKey(0xCB, 0x25); refreshToggles() }
        addRailKey("→") { sendKey(0xCD, 0x27); refreshToggles() }
        ctrlBtn = addRailKey("Ctrl") {
            stickyCtrl = !stickyCtrl
            refreshToggles()
        }
        altBtn = addRailKey("Alt") {
            stickyAlt = !stickyAlt
            refreshToggles()
        }
        addRailKey("F1-12") {
            fnRow.visibility = if (fnRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        dock.addView(railScroll)

        // Single clean primary row: [Input field] [PC] [↵] [✕]
        val inputRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        input = GameImeEditText(activity).apply {
            isLiveMode = { liveMode }
            sentinelChar = SENTINEL_CHAR
            getBackspaceCount = { watcherDeleteCounter }
            onUnbufferedBackspace = { count ->
                watcherDeleteCounter += count
                repeat(count) { onText("\b") }
            }
            onCommitEnter = { commitEnter() }
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_ACTION_SEND
            setTextColor(s.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = s.manrope
            background = null
            setPadding(s.dp(12), s.dp(8), s.dp(12), s.dp(8))
        }
        editText = input

        hintView = TextView(activity).apply {
            text = activity.getString(R.string.kbd_hint_simple)
            setTextColor(s.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = s.manrope
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(s.dp(12), s.dp(8), s.dp(12), s.dp(8))
            isClickable = false
            isFocusable = false
        }

        val inputBox = FrameLayout(activity).apply {
            background = s.rounded(s.bgSurface, 10, s.border)
            addView(
                hintView,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
            addView(
                input,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(cs: CharSequence?, start: Int, count: Int, after: Int) {
                if (!ignoreWatcher) {
                    hadSentinelBeforeEdit = cs != null && cs.isNotEmpty() && cs[0] == SENTINEL_CHAR
                }
            }
            override fun onTextChanged(cs: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(ed: Editable?) {
                if (ignoreWatcher) return
                if (!liveMode) {
                    updateHintVisibility()
                    return
                }
                val raw = ed?.toString().orEmpty()
                if (raw.isEmpty()) {
                    // The invisible sentinel itself was deleted via system keyboard Backspace (or whole buffer cleared).
                    val deleted = if (hadSentinelBeforeEdit) {
                        lastLiveVisible.length + 1
                    } else {
                        lastLiveVisible.length.coerceAtLeast(1)
                    }
                    watcherDeleteCounter += deleted
                    repeat(deleted) { onText("\b") }
                    resetLiveBuffer()
                    return
                }
                val curVisible = raw.replace(SENTINEL_STR, "")
                var common = 0
                val maxCommon = min(curVisible.length, lastLiveVisible.length)
                while (common < maxCommon && curVisible[common] == lastLiveVisible[common]) {
                    ++common
                }
                val deleted = lastLiveVisible.length - common
                val added = curVisible.substring(common)
                if (deleted > 0) {
                    watcherDeleteCounter += deleted
                    repeat(deleted) { onText("\b") }
                }
                if (added.isNotEmpty()) {
                    if (added.indexOf('\n') >= 0 || added.indexOf('\r') >= 0) {
                        val clean = added.replace("\r", "").replace("\n", "")
                        if (clean.isNotEmpty()) {
                            onText(clean)
                        }
                        commitEnter()
                        return
                    }
                    if (stickyCtrl || stickyAlt) {
                        val ch = added.first().uppercaseChar()
                        val dik = asciiToDik(ch)
                        val vk = ch.code
                        if (dik != 0) {
                            sendKey(dik, vk)
                            refreshToggles()
                            if (added.length > 1) onText(added.substring(1))
                            resetLiveBuffer()
                            return
                        } else {
                            stickyCtrl = false
                            stickyAlt = false
                            refreshToggles()
                            onText(added)
                        }
                    } else {
                        onText(added)
                    }
                }
                lastLiveVisible = curVisible
                val composingStart = if (ed != null) BaseInputConnection.getComposingSpanStart(ed) else -1
                if (curVisible.length > 96 && composingStart < 0) {
                    resetLiveBuffer()
                    return
                }
                updateHintVisibility()
            }
        })

        input.setOnEditorActionListener { _, actionId, event ->
            val isEnterAction = actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (actionId == EditorInfo.IME_ACTION_UNSPECIFIED &&
                    (event == null || event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            if (isEnterAction) {
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    commitEnter()
                }
                true
            } else {
                false
            }
        }

        pcToggleBtn = s.pillButton(activity.getString(R.string.kbd_pc_keys), sp = 11.5f, padH = 10, padV = 8) {
            pcKeysExpanded = !pcKeysExpanded
            railScroll.visibility = if (pcKeysExpanded) View.VISIBLE else View.GONE
            if (!pcKeysExpanded) fnRow.visibility = View.GONE
            refreshToggles()
        }

        val enterBtn = s.pillButton(activity.getString(R.string.kbd_send), primary = true, sp = 14f, padH = 14, padV = 7) {
            commitEnter()
        }
        val closeBtn = s.pillButton("✕", sp = 13f, padH = 10, padV = 8) { dismiss() }

        inputRow.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = s.dp(6)
        })
        inputRow.addView(pcToggleBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(6)
        })
        inputRow.addView(enterBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(6)
        })
        inputRow.addView(closeBtn)
        dock.addView(inputRow)

        resetLiveBuffer()
        refreshToggles()

        val dockLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        overlay.addView(dock, dockLp)

        // Track IME height and display cutout cleanly so the bar hugs the software keyboard without
        // sitting under landscape camera cutouts.
        val basePadH = s.dp(8)
        val basePadV = s.dp(6)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            overlay.setOnApplyWindowInsetsListener { _, insets ->
                val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                val cut = s.cutoutMargins(insets)
                dock.setPadding(basePadH + cut.left, basePadV, basePadH + cut.right, basePadV)
                dockLp.bottomMargin = imeBottom
                dock.layoutParams = dockLp
                insets
            }
        } else {
            overlay.setOnApplyWindowInsetsListener { _, insets ->
                val cut = s.cutoutMargins(insets)
                dock.setPadding(basePadH + cut.left, basePadV, basePadH + cut.right, basePadV)
                insets
            }
            val rect = Rect()
            val listener = ViewTreeObserver.OnGlobalLayoutListener {
                parent.getWindowVisibleDisplayFrame(rect)
                val imeBottom = (parent.height - rect.bottom).coerceAtLeast(0)
                if (dockLp.bottomMargin != imeBottom) {
                    dockLp.bottomMargin = imeBottom
                    dock.layoutParams = dockLp
                }
            }
            globalLayoutListener = listener
            parent.viewTreeObserver.addOnGlobalLayoutListener(listener)
        }

        parent.addView(
            overlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        overlay.requestApplyInsets()
        rootView = overlay

        input.requestFocus()
        input.post {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun sendKey(dik: Int, vk: Int) {
        val c = stickyCtrl
        val a = stickyAlt
        stickyCtrl = false
        stickyAlt = false
        onKeyPulse(dik, vk, c, a)
    }

    internal fun asciiToDik(ch: Char): Int = when (ch) {
        '1' -> 0x02; '2' -> 0x03; '3' -> 0x04; '4' -> 0x05; '5' -> 0x06
        '6' -> 0x07; '7' -> 0x08; '8' -> 0x09; '9' -> 0x0A; '0' -> 0x0B
        'A' -> 0x1E; 'B' -> 0x30; 'C' -> 0x2E; 'D' -> 0x20; 'E' -> 0x12; 'F' -> 0x21
        'G' -> 0x22; 'H' -> 0x23; 'I' -> 0x17; 'J' -> 0x24; 'K' -> 0x25; 'L' -> 0x26
        'M' -> 0x32; 'N' -> 0x31; 'O' -> 0x18; 'P' -> 0x19; 'Q' -> 0x10; 'R' -> 0x13
        'S' -> 0x1F; 'T' -> 0x14; 'U' -> 0x16; 'V' -> 0x2F; 'W' -> 0x11; 'X' -> 0x2D
        'Y' -> 0x15; 'Z' -> 0x2C
        ' ' -> 0x39
        else -> 0
    }

    fun dismiss(notifyDismissed: Boolean = true) {
        handler.removeCallbacksAndMessages(null)
        globalLayoutListener?.let {
            val vto = parent.viewTreeObserver
            if (vto.isAlive) vto.removeOnGlobalLayoutListener(it)
        }
        globalLayoutListener = null
        editText?.let { et ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(et.windowToken, 0)
        }
        editText = null
        val v = rootView ?: return
        rootView = null
        parent.removeView(v)
        if (notifyDismissed) {
            onDismissed()
        }
    }
}

internal data class ScreenMenuEntry(
    val dik: Int,
    val badge: String,
    val label: String,
    val isNativeOrder: Boolean
)

internal data class ScreenMenuPreviewState(
    val active: Boolean = false,
    val canceled: Boolean = false,
    val index: Int = -1,
    val total: Int = 0,
    val dik: Int = 0,
    val badge: String = "",
    val label: String = ""
)

/**
 * Custom anti-aliased Iron & Gold radial wedge wheel for live Warband B-menus, polls and orders
 * (`MenuSelectionMode.RADIAL`). Supports up to 8 wedges per page with center page-flip/collapse
 * and both direct tap and touch-drag-release selection.
 */
internal class RadialMenuWheelView(
    context: Context,
    private val s: InGameStyle,
    private val onHoverChanged: (ScreenMenuEntry?) -> Unit,
    private val onSelectItem: (ScreenMenuEntry) -> Unit,
    private val onCollapse: () -> Unit,
    private val onF1HoldStart: () -> Unit = {},
    private val onF1HoldEnd: () -> Unit = {},
    private val onF1DragLook: (Float, Float) -> Unit = { _, _ -> }
) : View(context) {

    private val holdHandler = Handler(Looper.getMainLooper())
    private var allItems: List<ScreenMenuEntry> = emptyList()
    private var currentPage: Int = 0
    private var hoveredIndex: Int = -1  // >=0 wedge on current page, -2 center hub, -1 none
    private var lastTouchDownInCenter: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var f1HoldActive: Boolean = false
    private var f1PendingIdx: Int = -1
    private var f1LastX: Float = 0f
    private var f1LastY: Float = 0f
    private val f1HoldRunnable = Runnable {
        val items = visiblePageItems()
        val item = items.getOrNull(f1PendingIdx)
        if (item != null && item.dik == ScreenMenuOverlay.DIK_F1 &&
            hoveredIndex == f1PendingIdx && activePointerId != MotionEvent.INVALID_POINTER_ID
        ) {
            f1HoldActive = true
            onF1HoldStart()
        }
    }

    fun cancelF1Hold() {
        holdHandler.removeCallbacks(f1HoldRunnable)
        f1PendingIdx = -1
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (f1HoldActive) {
            f1HoldActive = false
            onF1HoldEnd()
        }
    }

    private val bgFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE614171E.toInt()
    }
    private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x6EC8A45D.toInt()
    }
    private val centerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF2191D26.toInt()
    }
    private val centerActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x4EC8A45D.toInt()
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = s.dp(1).coerceAtLeast(2).toFloat()
        color = 0x99404756.toInt()
    }
    private val activeArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = s.dp(3).toFloat()
        color = s.gold
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = s.dp(2).toFloat()
        color = 0xAAC8A45D.toInt()
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = s.goldText
        typeface = s.manropeBold
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = s.textPrimary
        typeface = s.manropeBold
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
    }
    private val centerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = s.goldText
        typeface = s.manropeBold
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
    }

    private val outerRect = RectF()
    private val innerRect = RectF()
    private val wedgePath = Path()

    private val pageSize = 8

    fun setItems(items: List<ScreenMenuEntry>) {
        cancelF1Hold()
        val pageCount = ((items.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        allItems = items
        if (currentPage >= pageCount) currentPage = 0
        hoveredIndex = -1
        onHoverChanged(null)
        invalidate()
    }

    private fun pageCount(): Int = ((allItems.size + pageSize - 1) / pageSize).coerceAtLeast(1)

    private fun visiblePageItems(): List<ScreenMenuEntry> {
        if (allItems.isEmpty()) return emptyList()
        val start = (currentPage * pageSize).coerceAtMost(allItems.size - 1)
        val end = (start + pageSize).coerceAtMost(allItems.size)
        return allItems.subList(start, end)
    }

    private fun startAngleForCount(count: Int): Float =
        if (count == 2) 90f else (-90f - 180f / count)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val items = visiblePageItems()
        val count = items.size
        if (count == 0) return

        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = min(width, height) * 0.47f
        val innerR = outerR * 0.30f
        if (outerR <= innerR + 4f) return

        outerRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        innerRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)

        // Base dark iron disc
        canvas.drawCircle(cx, cy, outerR, bgFillPaint)

        val sweep = 360f / count
        val start0 = startAngleForCount(count)

        for (i in 0 until count) {
            val a0 = start0 + i * sweep
            val isHi = (i == hoveredIndex)
            if (isHi) {
                wedgePath.reset()
                wedgePath.arcTo(outerRect, a0, sweep, false)
                wedgePath.arcTo(innerRect, a0 + sweep, -sweep, false)
                wedgePath.close()
                canvas.drawPath(wedgePath, activeFillPaint)
                canvas.drawArc(outerRect, a0 + 1.5f, sweep - 3f, false, activeArcPaint)
            }
            // Radial divider line
            if (count > 1) {
                val rad = a0 * PI / 180.0
                val cosA = cos(rad).toFloat()
                val sinA = sin(rad).toFloat()
                canvas.drawLine(
                    cx + cosA * innerR, cy + sinA * innerR,
                    cx + cosA * outerR, cy + sinA * outerR,
                    borderPaint
                )
            }

            // Sector content (badge + ellipsized label)
            val midDeg = a0 + sweep * 0.5f
            val midRad = midDeg * PI / 180.0
            val textR = innerR + (outerR - innerR) * 0.54f
            val tx = cx + cos(midRad).toFloat() * textR
            val ty = cy + sin(midRad).toFloat() * textR

            val item = items[i]
            val maxChars = when {
                count <= 2 -> 14
                count <= 4 -> 11
                count <= 6 -> 9
                else -> 7
            }
            val shortLabel = item.label.trim().let {
                if (it.length > maxChars) it.substring(0, (maxChars - 1).coerceAtLeast(1)) + "…" else it
            }
            val badgeText = item.badge.ifBlank { "${i + 1}" }
            if (shortLabel.isNotBlank() && !shortLabel.equals(badgeText, ignoreCase = true)) {
                canvas.drawText(badgeText, tx, ty - s.dp(3), badgePaint)
                canvas.drawText(shortLabel, tx, ty + s.dp(11), labelPaint)
            } else {
                canvas.drawText(badgeText, tx, ty + s.dp(4), badgePaint)
            }
        }

        // Outer metallic rim & center hub
        canvas.drawCircle(cx, cy, outerR, outerRingPaint)
        canvas.drawCircle(cx, cy, innerR, if (hoveredIndex == -2) centerActivePaint else centerFillPaint)
        canvas.drawCircle(cx, cy, innerR, outerRingPaint)

        val pages = pageCount()
        val hubLabel = if (pages > 1) {
            context.getString(R.string.screen_menu_radial_page, currentPage + 1, pages)
        } else {
            "✕"
        }
        val fm = centerTextPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(hubLabel, cx, baseline, centerTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val items = visiblePageItems()
        if (items.isEmpty()) return false
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = min(width, height) * 0.47f
        val innerR = outerR * 0.30f

        fun resolveIndexAt(px: Float, py: Float): Int {
            val dx = px - cx
            val dy = py - cy
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist <= innerR) return -2
            if (dist > outerR * 1.18f) return -1
            val count = items.size
            val sweep = 360f / count
            val start0 = startAngleForCount(count)
            val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            var rel = (deg - start0) % 360f
            if (rel < 0f) rel += 360f
            return (rel / sweep).toInt().coerceIn(0, count - 1)
        }

        fun finishActivePointer() {
            holdHandler.removeCallbacks(f1HoldRunnable)
            f1PendingIdx = -1
            activePointerId = MotionEvent.INVALID_POINTER_ID
            if (f1HoldActive) {
                f1HoldActive = false
                hoveredIndex = -1
                lastTouchDownInCenter = false
                onHoverChanged(null)
                invalidate()
                onF1HoldEnd()
                return
            }
            val idx = hoveredIndex
            hoveredIndex = -1
            onHoverChanged(null)
            invalidate()
            if (idx >= 0 && idx < items.size) {
                onSelectItem(items[idx])
            } else if (idx == -2 && lastTouchDownInCenter) {
                if (pageCount() > 1) {
                    currentPage = (currentPage + 1) % pageCount()
                    invalidate()
                } else {
                    onCollapse()
                }
            }
            lastTouchDownInCenter = false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val px = event.getX(0)
                val py = event.getY(0)
                val dist = hypot((px - cx).toDouble(), (py - cy).toDouble()).toFloat()
                if (dist > outerR * 1.06f) return false  // Let outside taps reach game camera
                activePointerId = event.getPointerId(0)
                val idx = resolveIndexAt(px, py)
                lastTouchDownInCenter = (idx == -2)
                f1LastX = px
                f1LastY = py
                holdHandler.removeCallbacks(f1HoldRunnable)
                f1PendingIdx = -1
                if (hoveredIndex != idx) {
                    hoveredIndex = idx
                    onHoverChanged(items.getOrNull(idx))
                    invalidate()
                }
                if (idx >= 0 && items[idx].dik == ScreenMenuOverlay.DIK_F1) {
                    f1PendingIdx = idx
                    holdHandler.postDelayed(f1HoldRunnable, ScreenMenuOverlay.F1_RADIAL_HOLD_DELAY_MS)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    event.findPointerIndex(activePointerId)
                } else {
                    -1
                }
                if (ptrIdx < 0) return true
                val px = event.getX(ptrIdx)
                val py = event.getY(ptrIdx)
                if (f1HoldActive) {
                    val ddx = px - f1LastX
                    val ddy = py - f1LastY
                    f1LastX = px
                    f1LastY = py
                    onF1DragLook(ddx, ddy)
                    return true
                }
                f1LastX = px
                f1LastY = py
                val idx = resolveIndexAt(px, py)
                if (idx != f1PendingIdx) {
                    holdHandler.removeCallbacks(f1HoldRunnable)
                    f1PendingIdx = -1
                }
                if (hoveredIndex != idx) {
                    hoveredIndex = idx
                    onHoverChanged(items.getOrNull(idx))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (liftedId == activePointerId) {
                    finishActivePointer()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    finishActivePointer()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelF1Hold()
                hoveredIndex = -1
                lastTouchDownInCenter = false
                onHoverChanged(null)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Pure Android View overlay implementing all 4 on-screen B-menu / battle order selection formats:
 * - `MenuSelectionMode.DIRECT`  (0): Hidden (original direct tap on game text rows).
 * - `MenuSelectionMode.PANEL`   (1): Large scrollable Iron & Gold mobile list card with flip & collapse.
 * - `MenuSelectionMode.PREVIEW` (2): Non-intercepting top-center magnifier preview banner for hold-and-slide.
 * - `MenuSelectionMode.RADIAL`  (3): Large touch radial wheel with pagination, live hover label & collapse.
 */
internal class ScreenMenuOverlay(
    private val activity: Activity,
    private val parent: FrameLayout,
    private val onTriggerKey: (Int) -> Unit,
    private val onExpandedChanged: (Boolean) -> Unit,
    private val onHoldKey: (Int, Boolean) -> Unit = { _, _ -> },
    private val onDragLook: (Float, Float) -> Unit = { _, _ -> }
) {
    companion object {
        internal const val DIK_F1 = 0x3B
        internal const val F1_HOLD_DELAY_MS = 230L
        internal const val F1_RADIAL_HOLD_DELAY_MS = 260L
    }

    private val s = InGameStyle(activity)
    private val f1HoldHandler = Handler(Looper.getMainLooper())
    private var activeF1HoldRunnable: Runnable? = null
    private var f1HoldActive: Boolean = false
    private var pendingItemsRebuild: Boolean = false
    private var mode: Int = MenuSelectionMode.PANEL
    private var suppressedByModal: Boolean = false
    private var userCollapsed: Boolean = false
    private var dockRight: Boolean = false
    private var safeLeftPx: Int = 0
    private var safeRightPx: Int = 0
    private var safeTopPx: Int = 0
    private var lastExpandedReported: Boolean = false
    private var currentItems: List<ScreenMenuEntry> = emptyList()
    private var currentPreview: ScreenMenuPreviewState = ScreenMenuPreviewState()
    private var lastItemsSignature: String = ""

    // Root container sits above the game surface and below pause/keyboard overlays.
    private val host = FrameLayout(activity).apply {
        isClickable = false
        isFocusable = false
    }

    // Mode 1: Large Panel Card + Collapsed Chip
    private var panelCard: LinearLayout? = null
    private var panelTitleTv: TextView? = null
    private var panelListBox: LinearLayout? = null
    private var collapsedChip: TextView? = null

    // Mode 2: Hold-and-Slide Top Preview Banner (non-touch-intercepting)
    private var previewBanner: LinearLayout? = null
    private var previewBadgeTv: TextView? = null
    private var previewLabelTv: TextView? = null
    private var previewCounterTv: TextView? = null
    private var previewHintTv: TextView? = null

    // Mode 3: Radial Wheel Container
    private var radialBox: LinearLayout? = null
    private var radialHeaderLabelTv: TextView? = null
    private var radialWheel: RadialMenuWheelView? = null

    init {
        val insertIdx = (parent.childCount).coerceAtLeast(0)
        parent.addView(
            host,
            insertIdx,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        host.setOnApplyWindowInsetsListener { _, insets ->
            val cut = s.cutoutMargins(insets)
            if (safeLeftPx != cut.left || safeRightPx != cut.right || safeTopPx != cut.top) {
                safeLeftPx = cut.left
                safeRightPx = cut.right
                safeTopPx = cut.top
                applyDockGravity()
                applyRadialMargins()
            }
            insets
        }
        buildViews()
        host.requestApplyInsets()
        refreshVisibility()
    }

    fun setMode(newMode: Int) {
        val clamped = MenuSelectionMode.clamp(newMode)
        if (mode != clamped) {
            cancelActiveF1Hold()
            mode = clamped
            userCollapsed = false
            rebuildActiveContent()
            refreshVisibility()
        }
    }

    fun setSuppressedByModal(suppressed: Boolean) {
        if (suppressedByModal != suppressed) {
            suppressedByModal = suppressed
            if (suppressed) {
                cancelActiveF1Hold()
            }
            refreshVisibility()
        }
    }

    private fun beginF1FlagHold() {
        if (f1HoldActive || suppressedByModal) return
        f1HoldActive = true
        onHoldKey(DIK_F1, true)
        // Visually hide panel/wheel without setting GONE or removing child views so Android
        // keeps delivering ACTION_MOVE / ACTION_UP to the pressed F1 row/wedge while aiming.
        panelCard?.alpha = 0f
        radialBox?.alpha = 0f
        updatePreviewBanner()
    }

    private fun endF1FlagHold() {
        if (!f1HoldActive) return
        f1HoldActive = false
        onHoldKey(DIK_F1, false)
        panelCard?.alpha = 1f
        radialBox?.alpha = 1f
        if (pendingItemsRebuild) {
            pendingItemsRebuild = false
            rebuildActiveContent()
        }
        updatePreviewBanner()
        refreshVisibility()
    }

    internal fun cancelActiveF1Hold() {
        activeF1HoldRunnable?.let { f1HoldHandler.removeCallbacks(it) }
        activeF1HoldRunnable = null
        radialWheel?.cancelF1Hold()
        endF1FlagHold()
    }

    fun applyStateJson(jsonStr: String) {
        if (jsonStr.isBlank()) return
        try {
            val root = JSONObject(jsonStr)
            mode = MenuSelectionMode.clamp(root.optInt("mode", mode))
            val arr = root.optJSONArray("items")
            val nextItems = ArrayList<ScreenMenuEntry>(arr?.length() ?: 0)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val dik = o.optInt("dik", 0)
                    if (dik <= 0 || dik >= 256) continue
                    val badge = o.optString("badge", "")
                    val label = o.optString("label", "").ifBlank { badge }
                    val ord = o.optBoolean("ord", false)
                    nextItems.add(ScreenMenuEntry(dik = dik, badge = badge, label = label, isNativeOrder = ord))
                }
            }
            val pObj = root.optJSONObject("preview")
            val nextPreview = if (pObj != null) {
                ScreenMenuPreviewState(
                    active = pObj.optBoolean("active", false),
                    canceled = pObj.optBoolean("canceled", false),
                    index = pObj.optInt("index", -1),
                    total = pObj.optInt("total", 0),
                    dik = pObj.optInt("dik", 0),
                    badge = pObj.optString("badge", ""),
                    label = pObj.optString("label", "")
                )
            } else {
                ScreenMenuPreviewState()
            }

            val nextSig = buildString {
                for (it in nextItems) {
                    append(it.dik).append(':').append(it.badge).append(':').append(it.label).append('|')
                }
            }
            val itemsChanged = (nextSig != lastItemsSignature)
            if (nextItems.isEmpty()) {
                userCollapsed = false
            }
            currentItems = nextItems
            currentPreview = nextPreview
            if (itemsChanged) {
                lastItemsSignature = nextSig
                if (f1HoldActive) {
                    pendingItemsRebuild = true
                } else {
                    rebuildActiveContent()
                }
            }
            updatePreviewBanner()
            refreshVisibility()
        } catch (_: Throwable) {
        }
    }

    fun destroy() {
        cancelActiveF1Hold()
        reportExpanded(false)
        parent.removeView(host)
    }

    private fun buildViews() {
        val dm = activity.resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(s.dp(320))
        val screenH = dm.heightPixels.coerceAtLeast(s.dp(240))

        // --- Mode 1: Large Mobile Panel ---
        val panelW = min(s.dp(296), (screenW * 0.40f).roundToInt()).coerceAtLeast(s.dp(220))
        val panelMaxH = (screenH * 0.56f).roundToInt().coerceAtLeast(s.dp(170))
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = s.rounded(0xE813161D.toInt(), 14, 0x99C8A45D.toInt(), 1)
            setPadding(s.dp(10), s.dp(8), s.dp(10), s.dp(8))
            isClickable = true
            visibility = View.GONE
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(s.dp(2), 0, 0, s.dp(6))
        }
        val titleTv = s.label("", 12.5f, s.goldText, s.cinzel)
        panelTitleTv = titleTv
        header.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val flipBtn = s.pillButton("⇄", sp = 12f, padH = 8, padV = 3) {
            dockRight = !dockRight
            applyDockGravity()
        }
        val minBtn = s.pillButton("—", sp = 12f, padH = 9, padV = 3) {
            userCollapsed = true
            refreshVisibility()
        }
        header.addView(flipBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(5)
        })
        header.addView(minBtn)
        card.addView(header)

        val listBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        panelListBox = listBox
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(panelMaxH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(listBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panelCard = card
        host.addView(card, FrameLayout.LayoutParams(panelW, FrameLayout.LayoutParams.WRAP_CONTENT))

        // Collapsed Floating Chip (used by Panel & Radial modes when minimized)
        val chip = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = s.manropeBold
            setTextColor(s.goldText)
            background = s.rounded(0xE8171B24.toInt(), 18, s.gold, 1)
            setPadding(s.dp(14), s.dp(8), s.dp(14), s.dp(8))
            visibility = View.GONE
            setOnClickListener {
                userCollapsed = false
                refreshVisibility()
            }
        }
        collapsedChip = chip
        host.addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        applyDockGravity()

        // --- Mode 2: Hold-and-Slide Floating Top Preview Banner ---
        val banner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = s.rounded(0xF0151820.toInt(), 14, s.gold, 2)
            setPadding(s.dp(16), s.dp(10), s.dp(16), s.dp(9))
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pBadge = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = s.manropeBold
            setTextColor(s.onGold)
            gravity = Gravity.CENTER
            minWidth = s.dp(34)
            background = s.rounded(s.gold, 7)
            setPadding(s.dp(8), s.dp(3), s.dp(8), s.dp(3))
        }
        val pLabel = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = s.manropeBold
            setTextColor(s.textPrimary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = min(s.dp(420), (screenW * 0.58f).roundToInt())
        }
        val pCounter = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = s.manropeBold
            setTextColor(s.goldText)
        }
        topRow.addView(pBadge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(10)
        })
        topRow.addView(pLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(10)
        })
        topRow.addView(pCounter)
        val pHint = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = s.manrope
            setTextColor(s.textMuted)
            setPadding(0, s.dp(3), 0, 0)
        }
        banner.addView(topRow)
        banner.addView(pHint)
        previewBadgeTv = pBadge
        previewLabelTv = pLabel
        previewCounterTv = pCounter
        previewHintTv = pHint
        previewBanner = banner
        host.addView(
            banner,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = s.dp(12)
            }
        )

        // --- Mode 3: Large Touch Radial Wheel ---
        val wheelSize = min(s.dp(264), (screenH * 0.72f).roundToInt()).coerceAtLeast(s.dp(200))
        val rBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        val rBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = s.rounded(0xE8151820.toInt(), 12, 0x99C8A45D.toInt(), 1)
            setPadding(s.dp(10), s.dp(5), s.dp(6), s.dp(5))
        }
        val rLabel = TextView(activity).apply {
            text = activity.getString(R.string.screen_menu_radial_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = s.manropeBold
            setTextColor(s.goldText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = wheelSize - s.dp(54)
        }
        val rMinBtn = s.pillButton("—", sp = 11.5f, padH = 8, padV = 2) {
            userCollapsed = true
            refreshVisibility()
        }
        rBar.addView(rLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = s.dp(8)
        })
        rBar.addView(rMinBtn)
        val wheel = RadialMenuWheelView(
            context = activity,
            s = s,
            onHoverChanged = { hovered ->
                rLabel.text = if (hovered != null) {
                    "[${hovered.badge}] ${hovered.label}"
                } else {
                    activity.getString(R.string.screen_menu_radial_hint)
                }
            },
            onSelectItem = { chosen ->
                onTriggerKey(chosen.dik)
            },
            onCollapse = {
                userCollapsed = true
                refreshVisibility()
            },
            onF1HoldStart = { beginF1FlagHold() },
            onF1HoldEnd = { endF1FlagHold() },
            onF1DragLook = { dx, dy -> onDragLook(dx, dy) }
        )
        rBox.addView(rBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = s.dp(6)
        })
        rBox.addView(wheel, LinearLayout.LayoutParams(wheelSize, wheelSize))
        radialHeaderLabelTv = rLabel
        radialWheel = wheel
        radialBox = rBox
        host.addView(
            rBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply {
                marginEnd = s.dp(18) + safeRightPx
            }
        )
    }

    private fun applyRadialMargins() {
        (radialBox?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.marginEnd = s.dp(18) + safeRightPx
            radialBox?.layoutParams = lp
        }
    }

    private fun applyDockGravity() {
        val g = Gravity.TOP or (if (dockRight) Gravity.END else Gravity.START)
        (panelCard?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = g
            lp.topMargin = s.dp(52) + safeTopPx
            lp.marginStart = if (dockRight) 0 else s.dp(10) + safeLeftPx
            lp.marginEnd = if (dockRight) s.dp(10) + safeRightPx else 0
            panelCard?.layoutParams = lp
        }
        (collapsedChip?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = g
            lp.topMargin = s.dp(52) + safeTopPx
            lp.marginStart = if (dockRight) 0 else s.dp(10) + safeLeftPx
            lp.marginEnd = if (dockRight) s.dp(10) + safeRightPx else 0
            collapsedChip?.layoutParams = lp
        }
    }

    private fun rebuildActiveContent() {
        // Cancel any pending pre-hold F1 timer before detaching row views so it can never fire on a
        // removed row and leave DIK_F1 / alpha=0f permanently stuck.
        activeF1HoldRunnable?.let { f1HoldHandler.removeCallbacks(it) }
        activeF1HoldRunnable = null
        val items = currentItems
        val isOrders = items.any { it.isNativeOrder }
        panelTitleTv?.text = activity.getString(
            if (isOrders) R.string.screen_menu_orders_title else R.string.screen_menu_generic_title,
            items.size
        )
        collapsedChip?.text = if (mode == MenuSelectionMode.RADIAL) {
            activity.getString(R.string.screen_menu_radial_chip_label, items.size)
        } else {
            activity.getString(R.string.screen_menu_chip_label, items.size)
        }

        val box = panelListBox
        if (box != null) {
            box.removeAllViews()
            val touchSlopPx = s.dp(14).toFloat()
            items.forEachIndexed { idx, entry ->
                val idleBg = s.rounded(s.bgSurface, 10, s.border, 1)
                val pressBg = s.rounded(s.bgGoldTint, 10, s.gold, 1)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = s.dp(46)
                    background = idleBg
                    setPadding(s.dp(10), s.dp(7), s.dp(10), s.dp(7))
                    isClickable = true
                    if (entry.dik == DIK_F1) {
                        // F1 supports both quick tap (open movement orders / hold here) and
                        // press-and-hold (>= 230 ms) to summon Warband's distant yellow flag
                        // and steer the camera smoothly by dragging before releasing.
                        var activePointerId = MotionEvent.INVALID_POINTER_ID
                        var downX = 0f
                        var downY = 0f
                        var lastX = 0f
                        var lastY = 0f
                        var movedTooFar = false
                        var holdStarted = false
                        var holdRunnable: Runnable? = null
                        fun finishGesture(v: View, triggerTapIfEligible: Boolean) {
                            holdRunnable?.let { f1HoldHandler.removeCallbacks(it) }
                            if (activeF1HoldRunnable === holdRunnable) activeF1HoldRunnable = null
                            holdRunnable = null
                            activePointerId = MotionEvent.INVALID_POINTER_ID
                            v.background = idleBg
                            if (holdStarted) {
                                holdStarted = false
                                endF1FlagHold()
                            } else if (triggerTapIfEligible && !movedTooFar) {
                                onTriggerKey(entry.dik)
                            }
                        }
                        setOnTouchListener { v, ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    v.background = pressBg
                                    activePointerId = ev.getPointerId(0)
                                    val px = ev.getX(0)
                                    val py = ev.getY(0)
                                    downX = px
                                    downY = py
                                    lastX = px
                                    lastY = py
                                    movedTooFar = false
                                    holdStarted = false
                                    holdRunnable?.let { f1HoldHandler.removeCallbacks(it) }
                                    var created: Runnable? = null
                                    val r = Runnable {
                                        if (!movedTooFar && !suppressedByModal &&
                                            v.parent != null && activeF1HoldRunnable === created
                                        ) {
                                            holdStarted = true
                                            v.parent?.requestDisallowInterceptTouchEvent(true)
                                            beginF1FlagHold()
                                        }
                                    }
                                    created = r
                                    holdRunnable = r
                                    activeF1HoldRunnable = r
                                    f1HoldHandler.postDelayed(r, F1_HOLD_DELAY_MS)
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val ptrIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                                        ev.findPointerIndex(activePointerId)
                                    } else {
                                        -1
                                    }
                                    if (ptrIdx < 0) return@setOnTouchListener true
                                    val px = ev.getX(ptrIdx)
                                    val py = ev.getY(ptrIdx)
                                    if (holdStarted) {
                                        if (!f1HoldActive) {
                                            // Canceled externally (e.g. modal or pause) while finger still down.
                                            holdStarted = false
                                            movedTooFar = true
                                            activePointerId = MotionEvent.INVALID_POINTER_ID
                                            v.background = idleBg
                                            return@setOnTouchListener true
                                        }
                                        val ddx = px - lastX
                                        val ddy = py - lastY
                                        lastX = px
                                        lastY = py
                                        onDragLook(ddx, ddy)
                                        true
                                    } else {
                                        val dist = hypot((px - downX).toDouble(), (py - downY).toDouble()).toFloat()
                                        if (!movedTooFar && dist > touchSlopPx) {
                                            movedTooFar = true
                                            holdRunnable?.let { f1HoldHandler.removeCallbacks(it) }
                                            if (activeF1HoldRunnable === holdRunnable) activeF1HoldRunnable = null
                                            v.background = idleBg
                                            false
                                        } else {
                                            true
                                        }
                                    }
                                }
                                MotionEvent.ACTION_POINTER_UP -> {
                                    if (ev.getPointerId(ev.actionIndex) == activePointerId) {
                                        finishGesture(v, triggerTapIfEligible = true)
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP -> {
                                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                                        finishGesture(v, triggerTapIfEligible = true)
                                    }
                                    true
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    finishGesture(v, triggerTapIfEligible = false)
                                    true
                                }
                                else -> false
                            }
                        }
                        setOnClickListener {
                            onTriggerKey(entry.dik)
                        }
                    } else {
                        setOnTouchListener { v, ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> v.background = pressBg
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.background = idleBg
                            }
                            false
                        }
                        setOnClickListener {
                            onTriggerKey(entry.dik)
                        }
                    }
                }
                val badgeTv = TextView(activity).apply {
                    text = entry.badge.ifBlank { "${idx + 1}" }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = s.manropeBold
                    setTextColor(s.goldText)
                    gravity = Gravity.CENTER
                    minWidth = s.dp(34)
                    background = s.rounded(s.bgGoldTint, 7, 0x88C8A45D.toInt(), 1)
                    setPadding(s.dp(6), s.dp(4), s.dp(6), s.dp(4))
                }
                val labelTv = TextView(activity).apply {
                    text = entry.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = s.manropeBold
                    setTextColor(s.textPrimary)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                row.addView(
                    badgeTv,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = s.dp(10)
                    }
                )
                row.addView(labelTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(
                    row,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = s.dp(5)
                    }
                )
            }
        }
        radialWheel?.setItems(items)
        radialHeaderLabelTv?.text = activity.getString(R.string.screen_menu_radial_hint)
    }

    private fun updatePreviewBanner() {
        val b = previewBanner ?: return
        if (!suppressedByModal && f1HoldActive) {
            previewBadgeTv?.text = "F1"
            previewLabelTv?.text = activity.getString(R.string.screen_menu_f1_flag_title)
            previewCounterTv?.text = ""
            b.background = s.rounded(0xF0151820.toInt(), 14, s.gold, 2)
            previewHintTv?.text = activity.getString(R.string.screen_menu_f1_flag_hint)
            previewHintTv?.setTextColor(s.goldText)
            b.visibility = View.VISIBLE
            return
        }
        val p = currentPreview
        val show = !suppressedByModal && mode == MenuSelectionMode.PREVIEW && p.active && p.total > 0
        if (!show) {
            b.visibility = View.GONE
            return
        }
        previewBadgeTv?.text = p.badge.ifBlank { "${p.index + 1}" }
        previewLabelTv?.text = p.label.ifBlank { p.badge }
        previewCounterTv?.text = "${(p.index + 1).coerceAtLeast(1)} / ${p.total}"
        if (p.canceled) {
            b.background = s.rounded(0xF0241416.toInt(), 14, s.dangerBorder, 2)
            previewHintTv?.text = activity.getString(R.string.screen_menu_preview_canceled)
            previewHintTv?.setTextColor(s.dangerText)
        } else {
            b.background = s.rounded(0xF0151820.toInt(), 14, s.gold, 2)
            previewHintTv?.text = activity.getString(R.string.screen_menu_preview_hint)
            previewHintTv?.setTextColor(s.textMuted)
        }
        b.visibility = View.VISIBLE
    }

    private fun refreshVisibility() {
        if (f1HoldActive && !suppressedByModal) {
            updatePreviewBanner()
            reportExpanded(true)
            return
        }
        val hasItems = !suppressedByModal && currentItems.isNotEmpty()
        val showPanel = hasItems && mode == MenuSelectionMode.PANEL && !userCollapsed
        val showRadial = hasItems && mode == MenuSelectionMode.RADIAL && !userCollapsed
        val showChip = hasItems && (mode == MenuSelectionMode.PANEL || mode == MenuSelectionMode.RADIAL) && userCollapsed

        panelCard?.visibility = if (showPanel) View.VISIBLE else View.GONE
        radialBox?.visibility = if (showRadial) View.VISIBLE else View.GONE
        collapsedChip?.visibility = if (showChip) View.VISIBLE else View.GONE
        updatePreviewBanner()

        reportExpanded(showPanel || showRadial)
    }

    private fun reportExpanded(expanded: Boolean) {
        if (lastExpandedReported != expanded) {
            lastExpandedReported = expanded
            onExpandedChanged(expanded)
        }
    }
}
