package com.mdmesh.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mdmesh.agent.R
import kotlin.math.roundToInt

/**
 * Draws [KioskScreen]s into the kiosk launcher. It owns one root view, set once, and changes only its children:
 * a new screen replaces them, a grid update ([KioskScreen.Grid.apps]) updates the cells in place, and [rebuild]
 * redraws the current screen after a configuration change (rotation, font size, display size, dark mode) without
 * the activity being recreated. It has no kiosk behaviour: taps go to [Actions].
 */
class KioskRenderer(private val activity: ComponentActivity, private val actions: Actions) {

    /** What the launcher's views can ask for; KioskLauncherActivity decides. */
    interface Actions {
        fun openApp(packageName: String)
        fun openAgain()
        fun requestExit()
    }

    private val root = FrameLayout(activity).apply {
        layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
    }
    private var screen: KioskScreen? = null
    private var backdropBitmap: Bitmap? = null
    private var backdropInfo: BackdropInfo? = null

    /** The image is drawn under this screen. */
    private var onImage = false

    /** The configuration's fit mode and focal point; a new one is drawn at once, without a new decode. */
    var placement: Placement = Placement.DEFAULT
        set(next) {
            if (next == field) return
            field = next
            val s = screen ?: return
            onImage = activity.paintKioskBackground(root, s, backdropBitmap, backdropInfo, next)
            plates.changed()
        }
    private var grid: GridViews? = null

    private class GridViews(val views: KioskViews, val cells: AppGridLayout, val empty: View, val column: View)

    /** The window's navigation-bar insets, from the last insets dispatch (Android 15+; none before). */
    private var navBar: Insets = Insets.NONE

    /** Plates follow the text wherever it is drawn: after any layout and any scroll, at most once a frame. */
    private val plates = PlateFrames(root, ::updatePlates)

    init {
        activity.setContentView(root)
        // Android 15 draws edge to edge: the kiosk background runs under the bars, the content stays clear of them.
        SystemBars.fit(activity, root, KioskPalette.DEFAULT.background) { insets ->
            // Where the navigation bar is now (a rotation moves a 3-button bar to a side): its icons follow the
            // image under it.
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            if (nav != navBar) {
                navBar = nav
                plates.changed()
            }
        }
    }

    fun render(next: KioskScreen) {
        val previous = screen
        screen = next
        val cells = grid
        if (cells != null && next is KioskScreen.Grid && sameGrid(previous, next)) {
            showApps(cells, next.apps)
        } else if (previous != next) {
            build(next)
        }
    }

    /** Draws the current screen again from scratch: sizes, fonts and resources may have changed. */
    fun rebuild() {
        screen?.let(::build)
    }

    /**
     * The kiosk's background image (null: none) and its [BackdropInfo]: painted behind every screen from now on,
     * the current one included. Text gets plates when an image comes or goes (a rebuild); otherwise the backdrop and
     * the plates' opacities are only worked out again.
     */
    fun setBackdrop(bitmap: Bitmap?, info: BackdropInfo?) {
        val platesChange = (bitmap != null) != (backdropBitmap != null)
        backdropBitmap = bitmap
        backdropInfo = info
        val s = screen ?: return
        if (platesChange) {
            build(s)
        } else {
            onImage = activity.paintKioskBackground(root, s, bitmap, info, placement)
            plates.changed()
        }
    }

    /** Everything that follows the layout: row plates, the dim, plate opacities, the bar icons. */
    private fun updatePlates(scan: TextPlates.Scan) {
        val s = screen ?: return
        val look = TextPlates.Look(s.palette, placement, navBar)
        val painted = TextPlates.update(root, scan, backdropInfo.takeIf { onImage }, look) ?: return
        activity.updateSystemBarIcons(painted.statusBar, painted.navigationBar)
    }

    private fun build(s: KioskScreen) {
        onImage = activity.paintKioskBackground(root, s, backdropBitmap, backdropInfo, placement)
        root.removeAllViews()
        plates.viewsChanged()
        grid = null
        val v = KioskViews(activity, s.palette, onImage = backdropBitmap != null && s != KioskScreen.Idle)
        when (s) {
            KioskScreen.Idle -> root.addView(centred(v, idle(v), s.exit))
            is KioskScreen.Splash -> root.addView(centred(v, v.splash(activity, s), s.exit))
            is KioskScreen.Grid -> {
                root.addView(grid(v, s))
                if (s.exit == KioskExit.VISIBLE) {
                    val button = v.exitButton(activity, actions::requestExit).apply {
                        // The grid ends with room for the button as measured (taller at large font scales): at the end
                        // of the scroll no label or plate is under it. Worked out in the column's own measure pass.
                        (grid?.column as? GridColumn)?.exit = this
                    }
                    root.addView(
                        button,
                        FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                            setMargins(v.dp(SPACE_24), v.dp(SPACE_24), v.dp(SPACE_24), v.dp(SPACE_24))
                        },
                    )
                }
            }
            is KioskScreen.Hold -> root.addView(centred(v, hold(v), s.exit))
        }
        if (s.exit == KioskExit.GESTURE) {
            val size = v.dp(GESTURE_TARGET_DP)
            root.addView(
                gestureExit(activity, actions::requestExit),
                FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END),
            )
        }
        // TalkBack announces the pane title when the screen changes (grid to hold, splash to grid).
        ViewCompat.setAccessibilityPaneTitle(root, s.paneTitle(activity))
    }

    private fun grid(v: KioskViews, s: KioskScreen.Grid): View {
        // Cells are at least the icon plus 24dp wide (wider with large fonts); the grid works out its columns from its
        // own width.
        val slot = GridColumns.slotDp(s.iconSize.dp, activity.resources.configuration.fontScale)
        val hideHeader = s.title == ""
        val cells = AppGridLayout(activity).apply {
            slotPx = v.dp(slot)
            val side = v.gutter - v.dp(SPACE_8) // cells carry 8dp of their own, so icons sit in from the gutter
            setPadding(side, if (hideHeader) 0 else v.dp(SPACE_8), side, 0)
        }
        val empty = v.emptyNotice(activity.getString(R.string.kiosk_empty)).apply { visibility = View.GONE }
        // Room under the last row, so the floating Exit kiosk button never covers an app.
        val bottom = if (s.exit == KioskExit.VISIBLE) EXIT_BUTTON_RESERVE else SPACE_24
        val column = GridColumn(activity).apply {
            grid = cells
            iconPx = v.dp(s.iconSize.dp)
            setPadding(0, v.dp(SPACE_24), 0, v.dp(bottom))
            if (!hideHeader) {
                val headerText = s.title?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.kiosk_header)
                val header = v.text(headerText, TITLE_SP, v.palette.text, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                ViewCompat.setAccessibilityHeading(header, true)
                addView(v.inGutter(header, 0))
            }
            s.missingApp?.let { pkg ->
                // The agent itself is installed, but never opened in its kiosk (its status screen closes there).
                val text = if (pkg == activity.packageName) {
                    activity.getString(R.string.kiosk_app_is_agent)
                } else {
                    activity.getString(R.string.kiosk_app_missing, pkg)
                }
                val notice = v.emptyNotice(text)
                addView(v.inGutter(notice, v.dp(SPACE_16)))
            }
            addView(v.inGutter(empty, v.dp(SPACE_16)))
            addView(cells)
        }
        grid = GridViews(v, cells, empty, column).also { showApps(it, s.apps) }
        return ScrollView(activity).apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
            addView(column)
            // The image stays put while the grid scrolls over it.
            plates.follow(this)
            // No stretch (Android 12+) or glow at the ends: a stretch moves the drawn text without a scroll, so the
            // plates would be worked out for where it isn't.
            overScrollMode = View.OVER_SCROLL_NEVER
        }
    }

    /**
     * The apps in the grid; with none installed, the empty notice instead, so the kiosk is never a bare screen.
     * Nothing while they load.
     */
    private fun showApps(g: GridViews, apps: List<KioskApp>?) {
        g.empty.visibility = if (apps?.isEmpty() == true) View.VISIBLE else View.GONE
        val iconPx = (screen as? KioskScreen.Grid)?.iconSize?.let { g.views.dp(it.dp) } ?: return
        g.cells.submit(
            apps.orEmpty(),
            key = { it.packageName },
            create = { app ->
                g.views.appCell(iconPx).apply { setOnClickListener { actions.openApp(app.packageName) } }
            },
            bind = g.views::bindAppCell,
        )
    }

    /** The no-kiosk screen: the v2 wordmark and "Managed device", in the launcher's default colours. */
    private fun idle(v: KioskViews): View {
        val mark = View(activity).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val name = v.text("", WORDMARK_SP, v.palette.text)
        val wordmark = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL }
            addView(mark)
            addView(name)
        }
        Wordmark.bind(mark, name, activity.getString(R.string.brand_name), v.palette.text, v.palette.secondary)
        return v.centredColumn().apply {
            addView(wordmark)
            addView(
                v.centredLine(activity.getString(R.string.kiosk_idle_subtitle), BODY_SP, v.palette.secondary, SPACE_8),
            )
        }
    }

    private fun hold(v: KioskViews): View = v.centredColumn().apply {
        addView(v.icon(R.drawable.ic_v2_info, HOLD_ICON_DP, v.palette.text))
        val title =
            v.centredLine(activity.getString(R.string.kiosk_hold_title), TITLE_SP, v.palette.text, SPACE_16, true)
        ViewCompat.setAccessibilityHeading(title, true)
        addView(title)
        addView(v.centredLine(activity.getString(R.string.kiosk_hold_message), BODY_SP, v.palette.secondary, SPACE_8))
        addView(
            v.filledButton(activity.getString(R.string.kiosk_hold_retry)).apply {
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = v.dp(SPACE_16) }
                setOnClickListener { actions.openAgain() }
            },
        )
    }

    /**
     * A centred screen (idle, splash, hold) inside a viewport-filling [ScrollView], above any visible Exit kiosk
     * button so large fonts or short landscape screens scroll instead of overlapping the exit button.
     */
    private fun centred(v: KioskViews, content: View, exit: KioskExit): View {
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
            plates.follow(this)
        }
        if (exit != KioskExit.VISIBLE) {
            scroll.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            return scroll
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(
                v.exitButton(activity, actions::requestExit),
                LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setMargins(v.dp(SPACE_24), v.dp(EXIT_AIR_DP), v.dp(SPACE_24), v.dp(SPACE_24))
                },
            )
        }
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val GESTURE_TARGET_DP = 72
        const val SPACE_8 = 8
        const val SPACE_16 = 16
        const val SPACE_24 = 24
        /** The visible Exit kiosk button's 48dp plus its 24dp margin, plus 8dp of air. */
        const val EXIT_BUTTON_RESERVE = 80
        const val HOLD_ICON_DP = 32
        const val TITLE_SP = KioskViews.TITLE_SP
        const val BODY_SP = KioskViews.BODY_SP
        const val WORDMARK_SP = 24f
    }
}

/** What TalkBack announces when [this] screen appears: its title, or the splash's line. */
private fun KioskScreen.paneTitle(context: Context): String = when (this) {
    KioskScreen.Idle -> context.getString(R.string.kiosk_idle_subtitle)
    is KioskScreen.Splash -> message(context)
    is KioskScreen.Grid -> title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.kiosk_header)
    is KioskScreen.Hold -> context.getString(R.string.kiosk_hold_title)
}

/** The splash's line: "Opening <app>…" once the app's name is known. */
private fun KioskScreen.Splash.message(context: Context): String =
    appName?.let { context.getString(R.string.kiosk_opening, it) } ?: context.getString(R.string.kiosk_loading)

/**
 * The grid screen's column: the header and the empty notice above [grid] start where its first icon starts, in any
 * orientation and column count. Their side margins are set from [AppGridLayout.iconStart] before each measure, so
 * they never lag a frame behind the grid.
 */
private class GridColumn(context: Context) : LinearLayout(context) {

    /** The grid the other children line up with, and the icon size its cells centre. */
    var grid: AppGridLayout? = null
    var iconPx: Int = 0

    init {
        orientation = VERTICAL
        clipToPadding = false // the header's plate reaches into the top padding
    }

    /** The floating Exit button, if any: the column ends with room for it. */
    var exit: View? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        exit?.let { button ->
            // As the root will measure it (WRAP_CONTENT): its height plus its bottom margin plus 8dp of air. Set here,
            // before this column measures, so no layout pass is ever repeated for it.
            // At the width the root gives it: the column's (the root's content) less the button's own side margins.
            val lp = button.layoutParams as? MarginLayoutParams
            val sides = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
            val width = maxOf(0, MeasureSpec.getSize(widthMeasureSpec) - sides)
            button.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val margin = lp?.bottomMargin ?: 0
            val room = button.measuredHeight + margin + (EXIT_AIR_DP * resources.displayMetrics.density).roundToInt()
            if (paddingBottom != room) setPadding(paddingLeft, paddingTop, paddingRight, room)
        }
        val g = grid
        if (g != null) {
            val start = g.iconStart(MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd, iconPx)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child === g) continue
                // A plated header starts its plate's padding earlier, so its text still lines up with the icon.
                val inset = (child.background as? TextPlate)?.let { child.paddingLeft } ?: 0
                (child.layoutParams as MarginLayoutParams).apply {
                    marginStart = start - inset
                    marginEnd = start - inset
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** [next] is [previous] with other apps: update the cells, keep the rest. */
private fun sameGrid(previous: KioskScreen?, next: KioskScreen.Grid): Boolean =
    previous is KioskScreen.Grid && previous.copy(apps = null) == next.copy(apps = null)

/** The splash: a spinner and what is opening. */
private fun KioskViews.splash(activity: ComponentActivity, s: KioskScreen.Splash): View = centredColumn().apply {
    addView(spinner())
    addView(centredLine(s.message(activity), SPLASH_TEXT_SP, palette.text, topDp = SPLASH_GAP_DP))
}

private fun KioskViews.exitButton(activity: ComponentActivity, onExit: () -> Unit): View =
    outlinedButton(activity.getString(R.string.kiosk_exit_button)).apply {
        tag = TextPlates.CONTROL // the dim brings it to 3:1 over the image
        setOnClickListener { onExit() }
    }

/**
 * Invisible top-right corner target; 7 taps within 3 seconds opens the exit prompt. Hidden from TalkBack and keyboard
 * focus: it is a secret way out (and 7 quick taps can't be made with TalkBack on; such kiosks use the visible exit,
 * or exit from the console).
 */
private fun gestureExit(activity: ComponentActivity, onExit: () -> Unit): View = View(activity).apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    var taps = 0
    var first = 0L
    setOnClickListener {
        val nowMs = System.currentTimeMillis()
        if (nowMs - first > GESTURE_WINDOW_MS) { taps = 0; first = nowMs }
        if (++taps >= GESTURE_TAPS) { taps = 0; onExit() }
    }
    isFocusable = false
}

private const val GESTURE_TAPS = 7
private const val GESTURE_WINDOW_MS = 3_000L
private const val SPLASH_TEXT_SP = 16f
private const val SPLASH_GAP_DP = 16

private const val EXIT_AIR_DP = 8
