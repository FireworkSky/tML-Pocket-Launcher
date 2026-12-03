package app.com.tmlpocket.feature.game

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import app.com.tmlpocket.R
import app.com.tmlpocket.core.platform.AndroidBridge
import app.com.tmlpocket.core.platform.NativeCoreClr
import app.com.tmlpocket.feature.launcher.LauncherSettings
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The overlay only intercepts its handle and ball. The tools dialog owns its own window. */
internal class GameToolsOverlay(private val activity: GameActivity) : FrameLayout(activity) {
    private val strings = LauncherSettings(activity).localizedContext()
    private val preferences = activity.getSharedPreferences("game-tools", Context.MODE_PRIVATE)
    private var horizontal = preferences.getFloat("x", 1f)
    private var vertical = preferences.getFloat("y", .25f)
    private val ball = ImageButton(context)
    private val handle = FrameLayout(context)
    private var tucked = true
    private var edge = preferences.getInt("edge", if (horizontal < .5f) Gravity.LEFT else Gravity.RIGHT)
    private val stripe = View(context)
    private var dialog: AlertDialog? = null
    private var sharing = false
    private val fps = TextView(context)
    private var simulateMouse = preferences.getBoolean("simulateMouse", false)
    private var showFps = preferences.getBoolean("fps", false)
    private val refreshFps = object : Runnable {
        override fun run() {
            val pssKiB = AndroidBridge.recentProcessPssKiB()
            val ram = if (pssKiB > 0) "${(pssKiB + 512L) / 1024} MiB" else "—"
            fps.text = strings.getString(R.string.game_tools_performance_value, AndroidBridge.recentFrameRate(), ram)
            postDelayed(this, 1000)
        }
    }

    init {
        activity.setTouchMouseEnabled(simulateMouse)
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        visibility = GONE
        ball.apply {
            setImageResource(R.drawable.pocket_launcher_foreground)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            background = panelBackground().apply { shape = GradientDrawable.OVAL }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            elevation = dp(3).toFloat()
            contentDescription = strings.getString(R.string.game_tools)
            setOnClickListener { showTools() }
            isFocusable = false
            isFocusableInTouchMode = false
        }
        addView(ball, LayoutParams(dp(44), dp(44)))
        enableDragging()
        stripe.apply {
            background = GradientDrawable().apply {
                setColor(0x66ffffff)
                setStroke(dp(1), 0x66000000)
                cornerRadius = dp(3).toFloat()
            }
        }
        handle.addView(stripe, LayoutParams(dp(5), dp(30), Gravity.CENTER))
        handle.contentDescription = strings.getString(R.string.game_tools_restore)
        handle.setOnClickListener { setTucked(false) }
        handle.isFocusable = false
        handle.isFocusableInTouchMode = false
        addView(handle, LayoutParams(dp(20), dp(48)))
        fps.apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = panelBackground()
        }
        addView(fps, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        applyTuckedState()
    }

    private fun setTucked(value: Boolean) {
        if (value) {
            val left = ball.left - leftLimit
            val right = rightLimit - ball.right
            val top = ball.top - topLimit
            val bottom = bottomLimit - ball.bottom
            edge = when (minOf(left, right, top, bottom)) {
                left -> Gravity.LEFT
                right -> Gravity.RIGHT
                top -> Gravity.TOP
                else -> Gravity.BOTTOM
            }
        }
        tucked = value
        if (value) preferences.edit().putInt("edge", edge).apply()
        applyTuckedState()
    }

    private fun applyTuckedState() {
        if (tucked) {
            val alongTopOrBottom = edge == Gravity.TOP || edge == Gravity.BOTTOM
            handle.layoutParams = if (alongTopOrBottom) LayoutParams(dp(48), dp(20)) else LayoutParams(dp(20), dp(48))
            stripe.layoutParams = if (alongTopOrBottom) LayoutParams(dp(30), dp(5), Gravity.CENTER)
                else LayoutParams(dp(5), dp(30), Gravity.CENTER)
        }
        ball.visibility = if (tucked) GONE else VISIBLE
        handle.visibility = if (tucked) VISIBLE else GONE
        updateFpsVisibility()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun panelBackground() = GradientDrawable().apply {
        setColor(0xcf142137.toInt())
        setStroke(dp(1), 0x669bb7df)
        cornerRadius = dp(10).toFloat()
    }

    private fun showTools() {
        if (dialog != null) return
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val popup = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(strings.getString(R.string.game_tools))
            .setView(ScrollView(context).apply { addView(panel) })
            .setNegativeButton(strings.getString(R.string.close), null)
            .create()
        fun action(label: Int, enabled: Boolean = true, run: () -> Unit) {
            panel.addView(android.widget.Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = strings.getString(label)
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
                isEnabled = enabled
                minHeight = dp(48)
                setOnClickListener { popup.dismiss(); run() }
            })
        }
        fun editLayout(editor: GameLayoutEditor) {
            if (!NativeCoreClr.nativeRequestControlEditor(editor.code, false)) {
                activity.showNotice(strings.getString(if (editor == GameLayoutEditor.TITLE)
                    R.string.game_tools_edit_title_unavailable else R.string.game_tools_edit_controls_unavailable), false)
            }
        }
        action(R.string.game_tools_edit_controls) { editLayout(GameLayoutEditor.CONTROLS) }
        action(R.string.game_tools_edit_inventory) { editLayout(GameLayoutEditor.INVENTORY) }
        action(R.string.game_tools_edit_hud) { editLayout(GameLayoutEditor.HUD) }
        action(R.string.game_tools_edit_title) { editLayout(GameLayoutEditor.TITLE) }
        panel.addView(Switch(context).apply {
            text = strings.getString(R.string.game_tools_simulate_mouse)
            isChecked = simulateMouse
            minHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            setOnCheckedChangeListener { _, enabled ->
                simulateMouse = enabled
                activity.setTouchMouseEnabled(enabled)
                preferences.edit().putBoolean("simulateMouse", enabled).apply()
            }
        })
        action(R.string.game_tools_keyboard) { AndroidBridge.postKeyboardRequest() }
        action(fpsActionLabel()) {
            showFps = !showFps
            preferences.edit().putBoolean("fps", showFps).apply()
            updateFpsVisibility()
        }
        action(R.string.game_tools_share, !sharing) { shareDiagnostics() }
        action(R.string.game_tools_tuck) { setTucked(true) }
        popup.setOnDismissListener { dialog = null }
        dialog = popup
        popup.window?.apply {
            setBackgroundDrawable(panelBackground())
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
        }
        popup.show()
    }

    fun closeMenu(): Boolean {
        val popup = dialog ?: return false
        popup.dismiss()
        return true
    }

    private fun fpsActionLabel() = if (showFps) R.string.game_tools_hide_fps else R.string.game_tools_show_fps

    private fun updateFpsVisibility() {
        fps.visibility = if (showFps && !tucked) VISIBLE else GONE
        removeCallbacks(refreshFps)
        if (fps.visibility == VISIBLE && isShown && windowVisibility == VISIBLE) refreshFps.run()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateFpsVisibility() else {
            removeCallbacks(refreshFps)
            closeMenu()
        }
    }

    private fun enableDragging() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var dragging = false
        ball.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = ball.left
                    originY = ball.top
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) {
                        dragging = true
                        closeMenu()
                    }
                    if (dragging) {
                        horizontal = ((originX + dx - leftLimit) / travelX.coerceAtLeast(1)).coerceIn(0f, 1f)
                        vertical = ((originY + dy - topLimit) / travelY.coerceAtLeast(1)).coerceIn(0f, 1f)
                        requestLayout()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    preferences.edit().putFloat("x", horizontal).putFloat("y", vertical).apply()
                } else ball.performClick()
            }
            true
        }
    }

    private val leftLimit get() = dp(6) + if (Build.VERSION.SDK_INT >= 28) rootWindowInsets?.displayCutout?.safeInsetLeft ?: 0 else 0
    private val topLimit get() = dp(6) + if (Build.VERSION.SDK_INT >= 28) rootWindowInsets?.displayCutout?.safeInsetTop ?: 0 else 0
    private val rightLimit get() = width - dp(6) - if (Build.VERSION.SDK_INT >= 28) rootWindowInsets?.displayCutout?.safeInsetRight ?: 0 else 0
    private val bottomLimit get() = height - dp(6) - if (Build.VERSION.SDK_INT >= 28) rootWindowInsets?.displayCutout?.safeInsetBottom ?: 0 else 0
    private val travelX get() = (rightLimit - leftLimit - ball.measuredWidth).coerceAtLeast(0)
    private val travelY get() = (bottomLimit - topLimit - ball.measuredHeight).coerceAtLeast(0)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(view: View, x: Int, y: Int) {
            val left = x.coerceIn(leftLimit, (rightLimit - view.measuredWidth).coerceAtLeast(leftLimit))
            val top = y.coerceIn(topLimit, (bottomLimit - view.measuredHeight).coerceAtLeast(topLimit))
            view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
        }
        if (tucked) {
            val x = when (edge) {
                Gravity.LEFT -> leftLimit
                Gravity.RIGHT -> rightLimit - handle.measuredWidth
                else -> leftLimit + ((rightLimit - leftLimit - handle.measuredWidth) * horizontal).roundToInt()
            }
            val y = when (edge) {
                Gravity.TOP -> topLimit
                Gravity.BOTTOM -> bottomLimit - handle.measuredHeight
                else -> topLimit + ((bottomLimit - topLimit - handle.measuredHeight) * vertical).roundToInt()
            }
            place(handle, x, y)
            return
        }
        place(ball, leftLimit + (travelX * horizontal).roundToInt(), topLimit + (travelY * vertical).roundToInt())
        val gap = dp(4)
        if (fps.visibility == VISIBLE) {
            val y = if (ball.bottom + gap + fps.measuredHeight <= bottomLimit) ball.bottom + gap
                    else ball.top - gap - fps.measuredHeight
            place(fps, ball.left + (ball.width - fps.measuredWidth) / 2, y)
        }
    }

    private fun shareDiagnostics() {
        if (sharing) return
        sharing = true
        activity.showNotice(strings.getString(R.string.game_tools_preparing), false)
        kotlin.concurrent.thread(name = "game-diagnostics") {
            val archive = runCatching { GameCrashReports.shareRun(activity.applicationContext) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                sharing = false
                archive.mapCatching {
                    activity.startActivity(GameCrashReports.shareIntent(it, strings.getString(R.string.share)))
                }.onFailure {
                    android.util.Log.e("tMLPocketLauncher", "Game diagnostics export failed", it)
                    activity.showNotice(strings.getString(R.string.game_tools_share_failed), true)
                }
            }
        }
    }
}
