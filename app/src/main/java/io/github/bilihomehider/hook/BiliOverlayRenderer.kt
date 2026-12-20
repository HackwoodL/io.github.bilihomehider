package io.github.bilihomehider.hook

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XposedHelpers
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.i18n.AppStrings
import io.github.bilihomehider.core.logic.TimeFormatter
import io.github.bilihomehider.core.model.BlockReason
import io.github.bilihomehider.core.model.GateDecision
import io.github.bilihomehider.core.model.ModuleConfig

/**
 * 哔哩哔哩宿主进程内的 Material 3 零依赖自适应渲染器。
 * - 自动跟随 B 站浅色（极简纸白 #FFFFFF + 低饱和 B 站粉 #D95B7F）与深色（AMOLED 纯黑 #000000 + 柔和樱粉 #EC7FA0）主题；
 * - 优先读取 B 站原生 MultipleThemeUtils.isNightTheme / GarbManager.getCurGarb().isNight()，再回退窗口背景亮度与系统夜间模式；
 * - 兼容 TintConstraintLayout（含四边父约束）、FrameLayout、SwipeRefreshLayout -> FrameLayout 等全部 6 大首页子分区容器；
 * - 底部自动预留光学补偿 padding（避开 @id/content 延伸至 TabHost 后方造成的下偏）。
 */
class BiliOverlayRenderer(
    private val evaluateCurrentGate: () -> GateDecision,
    private val onStartBrowseRequested: (minutes: Int, context: Context) -> Unit,
    private val onEndBrowseEarlyRequested: (context: Context) -> Unit,
    private val getBottomNavTopOnScreen: () -> Int? = { null }
) {

    private var floatingPill: TextView? = null

    private data class OverlayPalette(
        val isDark: Boolean,
        val bg: Int,
        val title: Int,
        val quote: Int,
        val statsBg: Int,
        val statsText: Int,
        val caption: Int,
        val footer: Int,
        val focusBadgeBg: Int,
        val focusBadgeText: Int,
        val focusBadgeStroke: Int,
        val hardcoreBadgeBg: Int,
        val hardcoreBadgeText: Int,
        val hardcoreBadgeStroke: Int,
        val cooldownBadgeBg: Int,
        val cooldownBadgeText: Int,
        val cooldownBadgeStroke: Int,
        val curfewBadgeBg: Int,
        val curfewBadgeText: Int,
        val curfewBadgeStroke: Int,
        val quotaBadgeBg: Int,
        val quotaBadgeText: Int,
        val quotaBadgeStroke: Int,
        val primaryBtnBg: Int,
        val primaryBtnText: Int,
        val mutedBtnBg: Int,
        val mutedBtnText: Int,
        val mutedBtnStroke: Int,
        val curfewBtnBg: Int,
        val curfewBtnText: Int,
        val curfewBtnStroke: Int,
        val quotaBtnBg: Int,
        val quotaBtnText: Int,
        val quotaBtnStroke: Int,
        val dialogBg: Int,
        val dialogStroke: Int,
        val chipBg: Int,
        val chipText: Int,
        val chipStroke: Int,
        val chipSelectedBg: Int,
        val chipSelectedText: Int,
        val chipSelectedStroke: Int,
        val inputBg: Int,
        val inputStroke: Int,
        val stepperBg: Int
    )

    // 低饱和 B 站樱粉强调色（深色 AMOLED 纯黑）
    private val darkPalette = OverlayPalette(
        isDark = true,
        bg = Color.BLACK,
        title = Color.parseColor("#F1F4F8"),
        quote = Color.parseColor("#9AA3B0"),
        statsBg = Color.parseColor("#14FFFFFF"),
        statsText = Color.parseColor("#8A95A5"),
        caption = Color.parseColor("#6D7785"),
        footer = Color.parseColor("#545D6A"),
        focusBadgeBg = Color.parseColor("#2B151D"),
        focusBadgeText = Color.parseColor("#F299B4"),
        focusBadgeStroke = Color.parseColor("#44F299B4"),
        hardcoreBadgeBg = Color.parseColor("#1D2228"),
        hardcoreBadgeText = Color.parseColor("#B0BEC5"),
        hardcoreBadgeStroke = Color.parseColor("#2AFFFFFF"),
        cooldownBadgeBg = Color.parseColor("#2E2314"),
        cooldownBadgeText = Color.parseColor("#FFCC80"),
        cooldownBadgeStroke = Color.parseColor("#44FFCC80"),
        curfewBadgeBg = Color.parseColor("#281D30"),
        curfewBadgeText = Color.parseColor("#CE93D8"),
        curfewBadgeStroke = Color.parseColor("#44CE93D8"),
        quotaBadgeBg = Color.parseColor("#2F1B1F"),
        quotaBadgeText = Color.parseColor("#F09CAA"),
        quotaBadgeStroke = Color.parseColor("#44F09CAA"),
        primaryBtnBg = Color.parseColor("#EC7FA0"),
        primaryBtnText = Color.parseColor("#330A18"),
        mutedBtnBg = Color.parseColor("#191D24"),
        mutedBtnText = Color.parseColor("#C2C9D2"),
        mutedBtnStroke = Color.parseColor("#30FFFFFF"),
        curfewBtnBg = Color.parseColor("#1D1924"),
        curfewBtnText = Color.parseColor("#C5B4CC"),
        curfewBtnStroke = Color.parseColor("#30CE93D8"),
        quotaBtnBg = Color.parseColor("#24191D"),
        quotaBtnText = Color.parseColor("#DAB0BA"),
        quotaBtnStroke = Color.parseColor("#30F09CAA"),
        dialogBg = Color.parseColor("#1A1E26"),
        dialogStroke = Color.parseColor("#26FFFFFF"),
        chipBg = Color.parseColor("#232833"),
        chipText = Color.parseColor("#C7CFD9"),
        chipStroke = Color.parseColor("#18FFFFFF"),
        chipSelectedBg = Color.parseColor("#361A24"),
        chipSelectedText = Color.parseColor("#F299B4"),
        chipSelectedStroke = Color.parseColor("#F299B4"),
        inputBg = Color.parseColor("#11151B"),
        inputStroke = Color.parseColor("#24FFFFFF"),
        stepperBg = Color.parseColor("#242A35")
    )

    // 低饱和 B 站樱粉强调色（浅色极简纸白）
    private val lightPalette = OverlayPalette(
        isDark = false,
        bg = Color.WHITE,
        title = Color.parseColor("#1A1D24"),
        quote = Color.parseColor("#5C6470"),
        statsBg = Color.parseColor("#F4F5F7"),
        statsText = Color.parseColor("#616A77"),
        caption = Color.parseColor("#7D8592"),
        footer = Color.parseColor("#9AA1AD"),
        focusBadgeBg = Color.parseColor("#FFF1F5"),
        focusBadgeText = Color.parseColor("#C84C71"),
        focusBadgeStroke = Color.parseColor("#2EC84C71"),
        hardcoreBadgeBg = Color.parseColor("#F1F3F5"),
        hardcoreBadgeText = Color.parseColor("#555E6B"),
        hardcoreBadgeStroke = Color.parseColor("#1F000000"),
        cooldownBadgeBg = Color.parseColor("#FFF5E6"),
        cooldownBadgeText = Color.parseColor("#B86B00"),
        cooldownBadgeStroke = Color.parseColor("#33B86B00"),
        curfewBadgeBg = Color.parseColor("#F5EEFA"),
        curfewBadgeText = Color.parseColor("#7B3FA0"),
        curfewBadgeStroke = Color.parseColor("#337B3FA0"),
        quotaBadgeBg = Color.parseColor("#FDF0F3"),
        quotaBadgeText = Color.parseColor("#B93B5C"),
        quotaBadgeStroke = Color.parseColor("#33B93B5C"),
        primaryBtnBg = Color.parseColor("#D95B7F"),
        primaryBtnText = Color.WHITE,
        mutedBtnBg = Color.parseColor("#F4F5F7"),
        mutedBtnText = Color.parseColor("#555E6B"),
        mutedBtnStroke = Color.parseColor("#1A000000"),
        curfewBtnBg = Color.parseColor("#F6F1FA"),
        curfewBtnText = Color.parseColor("#6D3A8C"),
        curfewBtnStroke = Color.parseColor("#267B3FA0"),
        quotaBtnBg = Color.parseColor("#FDF0F3"),
        quotaBtnText = Color.parseColor("#A53654"),
        quotaBtnStroke = Color.parseColor("#26B93B5C"),
        dialogBg = Color.WHITE,
        dialogStroke = Color.parseColor("#14000000"),
        chipBg = Color.parseColor("#F3F4F6"),
        chipText = Color.parseColor("#38404B"),
        chipStroke = Color.parseColor("#14000000"),
        chipSelectedBg = Color.parseColor("#FFF1F5"),
        chipSelectedText = Color.parseColor("#C84C71"),
        chipSelectedStroke = Color.parseColor("#C84C71"),
        inputBg = Color.parseColor("#F6F7F9"),
        inputStroke = Color.parseColor("#18000000"),
        stepperBg = Color.parseColor("#E9ECEF")
    )

    private fun resolvePalette(context: Context, config: ModuleConfig): OverlayPalette {
        if (!config.adaptiveOverlayTheme) return darkPalette

        detectBiliNightTheme(context)?.let { isNight ->
            return if (isNight) darkPalette else lightPalette
        }

        val hostBgDark = try {
            val act = findActivity(context)
            val bg = act?.window?.decorView?.background as? ColorDrawable
            if (bg != null && Color.alpha(bg.color) > 128) {
                val lum = (0.299 * Color.red(bg.color) + 0.587 * Color.green(bg.color) + 0.114 * Color.blue(bg.color)) / 255.0
                lum < 0.35
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
        val sysNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val isDark = hostBgDark ?: sysNight
        return if (isDark) darkPalette else lightPalette
    }

    /**
     * 优先通过 B 站原生 MultipleThemeUtils.isNightTheme(ctx)（theme_entries_current_key == 1）
     * 与 GarbManager.getCurGarb().isNight()（colorName == "black"）联合判断站内深浅模式。
     * 注意：Garb.isDarkMode() 在 B 站 v9.21.0 中表示状态栏深色文字（即浅色背景，默认 true），绝不可当作夜间主题使用。
     */
    private fun detectBiliNightTheme(context: Context): Boolean? {
        val cl = try {
            context.classLoader
        } catch (_: Throwable) {
            null
        } ?: return null

        var detectedAnySignal = false

        // 1. MultipleThemeUtils.isNightTheme(ctx)
        try {
            val themeCls = XposedHelpers.findClassIfExists(HookAnchors.MULTIPLE_THEME_UTILS_CLASS, cl)
            if (themeCls != null) {
                val res = XposedHelpers.callStaticMethod(themeCls, "isNightTheme", context)
                if (res is Boolean) {
                    detectedAnySignal = true
                    if (res) return true
                }
            }
        } catch (_: Throwable) {}

        // 2. GarbManager.getCurGarb().isNight()（仅当 colorName == "black" 时返回 true）
        try {
            val garbMgrCls = XposedHelpers.findClassIfExists(HookAnchors.GARB_MANAGER_CLASS, cl)
            if (garbMgrCls != null) {
                val garb = try {
                    XposedHelpers.callStaticMethod(garbMgrCls, "getCurGarb")
                } catch (_: Throwable) {
                    try {
                        val inst = XposedHelpers.getStaticObjectField(garbMgrCls, "INSTANCE")
                        if (inst != null) XposedHelpers.callMethod(inst, "getCurGarb") else null
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (garb != null) {
                    val isNight = try { XposedHelpers.callMethod(garb, "isNight") as? Boolean } catch (_: Throwable) { null }
                    if (isNight != null) {
                        detectedAnySignal = true
                        if (isNight) return true
                    }
                }
            }
        } catch (_: Throwable) {}

        return if (detectedAnySignal) false else null
    }

    /**
     * 针对 B 站不同分区根布局（如 IndexHotFragment 为 SwipeRefreshLayout -> FrameLayout），
     * 挑出能正常布局 MATCH_PARENT 叠加层的容器，同时绝不向上越界到 ViewPager。
     */
    fun resolveOverlayHost(root: ViewGroup): ViewGroup {
        val cn = root.javaClass.name.lowercase()
        if (cn.contains("swiperefresh") || cn.contains("refreshlayout")) {
            // 优先寻找 SwipeRefreshLayout 内部承载内容的非指示器子 ViewGroup（例如 IndexHotFragment 的 FrameLayout）
            for (i in 0 until root.childCount) {
                val c = root.getChildAt(i) as? ViewGroup ?: continue
                val ccn = c.javaClass.name.lowercase()
                if (ccn.contains("circle") || ccn.contains("header") || ccn.contains("footer") ||
                    ccn.contains("loading") || ccn.contains("spinner") || ccn.contains("recyclerview")
                ) {
                    continue
                }
                if (ccn.contains("framelayout") || ccn.contains("constraintlayout") ||
                    ccn.contains("relativelayout") || ccn.contains("coordinatorlayout") ||
                    ccn.contains("linearlayout")
                ) {
                    return c
                }
            }
            // 若内部无包裹容器，仅当 parent 不是 ViewPager 时才退回 parent
            val parent = root.parent as? ViewGroup
            if (parent != null) {
                val pcn = parent.javaClass.name.lowercase()
                if (!pcn.contains("viewpager") && (
                        pcn.contains("framelayout") || pcn.contains("relativelayout") ||
                        pcn.contains("constraintlayout") || pcn.contains("coordinatorlayout")
                    )
                ) {
                    return parent
                }
            }
        }
        return root
    }

    /**
     * 确保遮罩存在且与当前配置及深浅模式匹配；返回 true 表示本次新建或重建了遮罩。
     */
    fun ensureOverlay(root: ViewGroup, config: ModuleConfig, decision: GateDecision.Block): Boolean {
        val host = resolveOverlayHost(root)
        val existing = root.getTag(HookAnchors.KEY_OVERLAY_REF) as? View
        val existingVer = root.getTag(HookAnchors.KEY_OVERLAY_VERSION) as? Long
        val palette = resolvePalette(host.context, config)
        val existingHolder = existing?.getTag(TAG_HOLDER) as? OverlayHolder

        if (existing != null &&
            existing.parent === host &&
            existingVer == config.configVersion &&
            existingHolder?.isDark == palette.isDark
        ) {
            if (existing.visibility != View.VISIBLE) existing.visibility = View.VISIBLE
            if (host.childCount > 0 && host.getChildAt(host.childCount - 1) !== existing) {
                existing.bringToFront()
            }
            applyOpticalBottomPadding(existing, existingHolder.density)
            refreshOverlayBindings(existing, config, decision, palette)
            ensureOverlayTickerRunning(existing)
            return false
        }

        if (existing != null) {
            stopOverlayTicker(existing)
            try { (existing.parent as? ViewGroup)?.removeView(existing) } catch (_: Throwable) {}
        }

        val ctx = host.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()
        fun dpf(v: Float): Float = v * d
        val s = HostBridgeClient.resolveStrings(config.language)

        val isWideOrLandscape = ctx.resources.configuration.smallestScreenWidthDp >= 600 ||
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val overlay = FrameLayout(ctx).apply {
            tag = HookAnchors.OVERLAY_TAG
            setBackgroundColor(palette.bg)
            isClickable = true
            isFocusable = true
            elevation = dpf(16f)
            // @id/content 延伸至底栏 TabHost 后方，竖屏预留底部 padding 避免视觉下偏；横屏/平板交由实际测量决定
            setPadding(0, 0, 0, if (isWideOrLandscape) 0 else dp(56))
            syncForceDarkPolicy(this, palette.isDark)
        }

        val contentCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }

        val badgeView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        contentCol.addView(badgeView, wrapLp(bottomMargin = dp(18)))

        val titleView = TextView(ctx).apply {
            text = s.overlayTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTextColor(palette.title)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        contentCol.addView(titleView, wrapLp(bottomMargin = dp(10)))

        val quoteView = TextView(ctx).apply {
            text = s.resolveQuote(config.customQuote)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.quote)
            gravity = Gravity.CENTER
            setLineSpacing(dpf(4f), 1f)
            visibility = if (config.showHint) View.VISIBLE else View.GONE
        }
        contentCol.addView(quoteView, wrapLp(bottomMargin = dp(16)))

        val statsView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.statsText)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = roundedRect(
                fillColor = palette.statsBg,
                strokeColor = Color.TRANSPARENT,
                strokePx = 0,
                radiusPx = dpf(12f)
            )
        }
        contentCol.addView(statsView, wrapLp(bottomMargin = dp(24)))

        val actionButton = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(188)
            setPadding(dp(26), dp(12), dp(26), dp(12))
            isClickable = true
            isFocusable = true
        }
        contentCol.addView(actionButton, wrapLp(bottomMargin = dp(10)))

        val actionCaption = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.caption)
            gravity = Gravity.CENTER
        }
        contentCol.addView(actionCaption, wrapLp(bottomMargin = dp(24)))

        val footerView = TextView(ctx).apply {
            text = s.overlayFooterHint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.footer)
            gravity = Gravity.CENTER
            visibility = if (config.showHint) View.VISIBLE else View.GONE
        }
        contentCol.addView(footerView, wrapLp())

        val holder = OverlayHolder(
            badgeView = badgeView,
            titleView = titleView,
            quoteView = quoteView,
            statsView = statsView,
            actionButton = actionButton,
            actionCaption = actionCaption,
            footerView = footerView,
            density = d,
            isDark = palette.isDark
        )
        overlay.setTag(TAG_HOLDER, holder)

        actionButton.setOnClickListener { view ->
            onActionPillClicked(view)
        }

        val centerContainer = FrameLayout(ctx).apply {
            addView(
                contentCol,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }
        val scrollWrapper = ScrollView(ctx).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                centerContainer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        overlay.addView(
            scrollWrapper,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val hostLp = buildOverlayLayoutParams(host)
        host.addView(overlay, hostLp)
        overlay.bringToFront()
        overlay.post { applyOpticalBottomPadding(overlay, d) }
        root.setTag(HookAnchors.KEY_OVERLAY_REF, overlay)
        root.setTag(HookAnchors.KEY_OVERLAY_VERSION, config.configVersion)

        refreshOverlayBindings(overlay, config, decision, palette)
        ensureOverlayTickerRunning(overlay)
        return true
    }

    fun removeOverlay(root: ViewGroup) {
        try {
            val ov = root.getTag(HookAnchors.KEY_OVERLAY_REF) as? View ?: return
            stopOverlayTicker(ov)
            (ov.parent as? ViewGroup)?.removeView(ov)
            root.setTag(HookAnchors.KEY_OVERLAY_REF, null)
            root.setTag(HookAnchors.KEY_OVERLAY_VERSION, null)
        } catch (_: Throwable) {}
    }

    /**
     * 为不同宿主容器构造匹配 LayoutParams；对 ConstraintLayout（如 PegasusFragment 的 TintConstraintLayout）
     * 显式附加四边父约束（PARENT_ID = 0），防止未约束时折叠或偏移。
     */
    private fun buildOverlayLayoutParams(host: ViewGroup): ViewGroup.LayoutParams {
        val cn = host.javaClass.name.lowercase()
        if (cn.contains("constraintlayout")) {
            try {
                val lp = XposedHelpers.callMethod(host, "generateDefaultLayoutParams") as? ViewGroup.LayoutParams
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    applyParentConstraints(lp)
                    return lp
                }
            } catch (_: Throwable) {}
            try {
                val lpCls = XposedHelpers.findClassIfExists(
                    "androidx.constraintlayout.widget.ConstraintLayout\$LayoutParams",
                    host.javaClass.classLoader
                )
                if (lpCls != null) {
                    val lp = XposedHelpers.newInstance(
                        lpCls,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    ) as ViewGroup.LayoutParams
                    applyParentConstraints(lp)
                    return lp
                }
            } catch (_: Throwable) {}
        }
        return if (host is LinearLayout) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        } else {
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    private fun applyParentConstraints(lp: ViewGroup.LayoutParams) {
        // ConstraintLayout.LayoutParams.PARENT_ID == 0
        for (field in listOf("leftToLeft", "rightToRight", "startToStart", "endToEnd", "topToTop", "bottomToBottom")) {
            try {
                XposedHelpers.setIntField(lp, field, 0)
            } catch (_: Throwable) {}
        }
    }

    private fun applyOpticalBottomPadding(overlay: View, density: Float) {
        try {
            val maxPad = (104 * density).toInt()
            val bottomNavTop = getBottomNavTopOnScreen()
            val cfg = overlay.resources.configuration
            val isWideOrLandscape = cfg.smallestScreenWidthDp >= 600 ||
                cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
            val targetPad = if (bottomNavTop != null && overlay.height > 0) {
                val loc = IntArray(2)
                overlay.getLocationOnScreen(loc)
                val overlap = (loc[1] + overlay.height) - bottomNavTop
                overlap.coerceIn(0, maxPad)
            } else if (isWideOrLandscape) {
                0
            } else {
                (56 * density).toInt()
            }
            if (overlay.paddingBottom != targetPad) {
                overlay.setPadding(0, 0, 0, targetPad)
            }
        } catch (_: Throwable) {}
    }

    private fun refreshOverlayBindings(
        overlay: View,
        config: ModuleConfig,
        decision: GateDecision.Block,
        palette: OverlayPalette
    ) {
        val holder = overlay.getTag(TAG_HOLDER) as? OverlayHolder ?: return
        val s = HostBridgeClient.resolveStrings(config.language)
        val statsText = buildStatsCaption(config, decision, s)
        val cooldownSec = if (decision.reason == BlockReason.COOLDOWN) {
            ((decision.cooldownRemainingMs.coerceAtLeast(0L) + 999L) / 1000L)
        } else {
            -1L
        }
        val stateSig = "${palette.isDark}|${s.isEnglish}|${decision.reason}|$cooldownSec|$statsText|${config.timerEnabled}|${config.showQuotaOnOverlay}|${config.defaultSessionMinutes}|${config.cooldownMinutes}|${decision.curfewWindowText}"
        if (holder.lastStateSig == stateSig) return
        holder.lastStateSig = stateSig
        val d = holder.density
        val themeChanged = holder.isDark != palette.isDark
        if (themeChanged) {
            holder.isDark = palette.isDark
            syncForceDarkPolicy(overlay, palette.isDark)
            overlay.setBackgroundColor(palette.bg)
            holder.titleView.setTextColor(palette.title)
            holder.quoteView.setTextColor(palette.quote)
            holder.statsView.setTextColor(palette.statsText)
            holder.statsView.background = roundedRect(palette.statsBg, Color.TRANSPARENT, 0, 12f * d)
            holder.actionCaption.setTextColor(palette.caption)
            holder.footerView.setTextColor(palette.footer)
        }

        if (holder.lastIsEnglish != s.isEnglish) {
            holder.titleView.text = s.overlayTitle
            holder.quoteView.text = s.resolveQuote(config.customQuote)
            holder.footerView.text = s.overlayFooterHint
        }

        if (holder.lastBadgeReason != decision.reason || holder.lastIsEnglish != s.isEnglish || themeChanged) {
            holder.lastBadgeReason = decision.reason
            holder.lastIsEnglish = s.isEnglish
            when (decision.reason) {
                BlockReason.READY_TO_BROWSE -> {
                    holder.badgeView.text = s.badgeFocus
                    holder.badgeView.setTextColor(palette.focusBadgeText)
                    holder.badgeView.background = roundedRect(palette.focusBadgeBg, palette.focusBadgeStroke, (1 * d).toInt(), 999f)
                }
                BlockReason.TIMER_DISABLED -> {
                    holder.badgeView.text = s.badgeHardcore
                    holder.badgeView.setTextColor(palette.hardcoreBadgeText)
                    holder.badgeView.background = roundedRect(palette.hardcoreBadgeBg, palette.hardcoreBadgeStroke, (1 * d).toInt(), 999f)
                }
                BlockReason.COOLDOWN -> {
                    holder.badgeView.text = s.badgeCooldown
                    holder.badgeView.setTextColor(palette.cooldownBadgeText)
                    holder.badgeView.background = roundedRect(palette.cooldownBadgeBg, palette.cooldownBadgeStroke, (1 * d).toInt(), 999f)
                }
                BlockReason.CURFEW -> {
                    holder.badgeView.text = s.badgeCurfew
                    holder.badgeView.setTextColor(palette.curfewBadgeText)
                    holder.badgeView.background = roundedRect(palette.curfewBadgeBg, palette.curfewBadgeStroke, (1 * d).toInt(), 999f)
                }
                BlockReason.DAILY_MINUTES_EXCEEDED, BlockReason.DAILY_SESSIONS_EXCEEDED -> {
                    holder.badgeView.text = s.badgeQuotaFull
                    holder.badgeView.setTextColor(palette.quotaBadgeText)
                    holder.badgeView.background = roundedRect(palette.quotaBadgeBg, palette.quotaBadgeStroke, (1 * d).toInt(), 999f)
                }
            }
        }

        if (config.showQuotaOnOverlay && statsText != null) {
            if (holder.statsView.text?.toString() != statsText) holder.statsView.text = statsText
            if (holder.statsView.visibility != View.VISIBLE) holder.statsView.visibility = View.VISIBLE
        } else {
            if (holder.statsView.visibility != View.GONE) holder.statsView.visibility = View.GONE
        }

        if (!config.timerEnabled) {
            holder.actionButton.visibility = View.GONE
            holder.actionCaption.visibility = View.GONE
            return
        }

        holder.actionButton.visibility = View.VISIBLE
        when (decision.reason) {
            BlockReason.READY_TO_BROWSE -> {
                holder.actionButton.text = s.overlayBrowseButton
                holder.actionButton.setTextColor(palette.primaryBtnText)
                holder.actionButton.background = roundedRect(palette.primaryBtnBg, Color.TRANSPARENT, 0, 28f * d)
                holder.actionButton.alpha = 1f
                val cdText = s.formatDuration(config.cooldownMinutes)
                holder.actionCaption.text = if (config.cooldownMinutes > 0) {
                    s.overlayBrowseCaptionWithCooldown(config.defaultSessionMinutes, cdText)
                } else {
                    s.overlayBrowseCaptionNoCooldown(config.defaultSessionMinutes)
                }
                holder.actionCaption.visibility = View.VISIBLE
            }
            BlockReason.COOLDOWN -> {
                holder.actionButton.text = s.overlayCooldownButton(TimeFormatter.formatCountdown(decision.cooldownRemainingMs))
                holder.actionButton.setTextColor(palette.mutedBtnText)
                holder.actionButton.background = roundedRect(palette.mutedBtnBg, palette.mutedBtnStroke, (1 * d).toInt(), 28f * d)
                holder.actionButton.alpha = 0.9f
                holder.actionCaption.text = s.overlayCooldownCaption
                holder.actionCaption.visibility = View.VISIBLE
            }
            BlockReason.CURFEW -> {
                holder.actionButton.text = s.overlayCurfewButton(decision.curfewWindowText ?: "")
                holder.actionButton.setTextColor(palette.curfewBtnText)
                holder.actionButton.background = roundedRect(palette.curfewBtnBg, palette.curfewBtnStroke, (1 * d).toInt(), 28f * d)
                holder.actionButton.alpha = 0.9f
                holder.actionCaption.text = s.overlayCurfewCaption
                holder.actionCaption.visibility = View.VISIBLE
            }
            BlockReason.DAILY_MINUTES_EXCEEDED -> {
                holder.actionButton.text = s.overlayDailyMinButton
                holder.actionButton.setTextColor(palette.quotaBtnText)
                holder.actionButton.background = roundedRect(palette.quotaBtnBg, palette.quotaBtnStroke, (1 * d).toInt(), 28f * d)
                holder.actionButton.alpha = 0.9f
                holder.actionCaption.text = s.overlayDailyMinCaption(TimeFormatter.formatClockMinute(config.dayResetHour * 60))
                holder.actionCaption.visibility = View.VISIBLE
            }
            BlockReason.DAILY_SESSIONS_EXCEEDED -> {
                holder.actionButton.text = s.overlayDailySessButton
                holder.actionButton.setTextColor(palette.quotaBtnText)
                holder.actionButton.background = roundedRect(palette.quotaBtnBg, palette.quotaBtnStroke, (1 * d).toInt(), 28f * d)
                holder.actionButton.alpha = 0.9f
                holder.actionCaption.text = s.overlayDailySessCaption(decision.dailySessionsUsed, decision.dailyMaxSessions)
                holder.actionCaption.visibility = View.VISIBLE
            }
            BlockReason.TIMER_DISABLED -> {
                holder.actionButton.visibility = View.GONE
                holder.actionCaption.visibility = View.GONE
            }
        }
    }

    private fun buildStatsCaption(config: ModuleConfig, decision: GateDecision.Block, s: AppStrings): String? {
        val parts = ArrayList<String>()
        if (decision.interceptedToday > 0) {
            parts.add(s.overlayStatIntercepted(decision.interceptedToday))
        }
        if (config.dailyLimitEnabled) {
            parts.add(s.overlayStatBrowsedOf(decision.dailyUsedMinutes, decision.dailyMaxMinutes))
        } else if (decision.dailyUsedMinutes > 0) {
            parts.add(s.overlayStatBrowsed(decision.dailyUsedMinutes))
        }
        return if (parts.isEmpty()) null else parts.joinToString("  |  ")
    }

    private fun ensureOverlayTickerRunning(overlay: View) {
        val holder = overlay.getTag(TAG_HOLDER) as? OverlayHolder ?: return
        if (holder.tickerRunning) return
        val ticker = holder.ticker ?: object : Runnable {
            override fun run() {
                if (!overlay.isAttachedToWindow) {
                    holder.tickerRunning = false
                    return
                }
                val cfg = HostBridgeClient.config
                val decision = evaluateCurrentGate()
                if (decision is GateDecision.Block) {
                    val palette = resolvePalette(overlay.context, cfg)
                    refreshOverlayBindings(overlay, cfg, decision, palette)
                    val interval = if (decision.reason == BlockReason.COOLDOWN) 1000L else 5000L
                    overlay.postDelayed(this, interval)
                } else {
                    holder.tickerRunning = false
                }
            }
        }.also { holder.ticker = it }
        holder.tickerRunning = true
        overlay.removeCallbacks(ticker)
        overlay.postDelayed(ticker, 1000L)
    }

    private fun stopOverlayTicker(overlay: View) {
        val holder = overlay.getTag(TAG_HOLDER) as? OverlayHolder ?: return
        holder.tickerRunning = false
        holder.ticker?.let { try { overlay.removeCallbacks(it) } catch (_: Throwable) {} }
    }

    private fun onActionPillClicked(view: View) {
        try {
            HostBridgeClient.refreshConfigIfNeeded(bypassThrottle = true)
            val cfg = HostBridgeClient.config
            val s = HostBridgeClient.resolveStrings(cfg.language)
            val decision = evaluateCurrentGate()
            if (decision !is GateDecision.Block) return
            when (decision.reason) {
                BlockReason.READY_TO_BROWSE -> showDurationPickerDialog(view.context, cfg, decision)
                BlockReason.COOLDOWN -> toast(view.context, s.toastCooldownWait(TimeFormatter.formatCountdown(decision.cooldownRemainingMs)))
                BlockReason.CURFEW -> toast(view.context, s.toastCurfewActive(decision.curfewWindowText ?: ""))
                BlockReason.DAILY_MINUTES_EXCEEDED -> toast(view.context, s.toastDailyMinFull)
                BlockReason.DAILY_SESSIONS_EXCEEDED -> toast(view.context, s.toastDailySessFull)
                BlockReason.TIMER_DISABLED -> {}
            }
        } catch (t: Throwable) {
            XLog.e("处理放风按钮点击异常", t)
        }
    }

    private fun showDurationPickerDialog(
        context: Context,
        config: ModuleConfig,
        decision: GateDecision.Block
    ) {
        val s = HostBridgeClient.resolveStrings(config.language)
        val act = findActivity(context) ?: run {
            toast(context, s.toastDialogFailed)
            return
        }
        val palette = resolvePalette(act, config)
        val d = act.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()
        fun dpf(v: Float): Float = v * d

        val allowedMax = decision.allowedMaxMinutes.coerceAtLeast(1)
        val initialMinutes = config.defaultSessionMinutes.coerceIn(1, allowedMax)
        var selectedMinutes = initialMinutes
        var customMode = initialMinutes !in ModuleConfig.QUICK_DURATIONS_MIN

        val dialog = Dialog(act)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(palette.dialogBg, palette.dialogStroke, dp(1), dpf(28f))
            setPadding(dp(22), dp(22), dp(22), dp(18))
            syncForceDarkPolicy(this, palette.isDark)
        }

        card.addView(TextView(act).apply {
            text = s.pickerTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(palette.title)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, wrapLp(bottomMargin = dp(6)))

        val cdLabel = if (config.cooldownMinutes > 0) s.formatDuration(config.cooldownMinutes) else null
        val remDaily = if (config.dailyLimitEnabled && decision.dailyMaxMinutes > 0) {
            (decision.dailyMaxMinutes - decision.dailyUsedMinutes).coerceAtLeast(0)
        } else {
            null
        }
        card.addView(TextView(act).apply {
            text = s.pickerSubtitle(cdLabel, remDaily)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(palette.quote)
            setLineSpacing(dpf(3f), 1f)
        }, wrapLp(bottomMargin = dp(18)))

        val chipRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val customContainer = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(palette.inputBg, palette.inputStroke, dp(1), dpf(16f))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = if (customMode) View.VISIBLE else View.GONE
        }

        val customEdit = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(selectedMinutes.toString())
            setSelection(text.length)
            setTextColor(palette.title)
            setHintTextColor(palette.caption)
            hint = "1 - $allowedMax"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            background = null
            minWidth = dp(64)
        }

        val chipViews = ArrayList<Pair<Int?, TextView>>()

        fun refreshChips() {
            for ((mins, tv) in chipViews) {
                val enabled = mins == null || mins <= allowedMax
                val isSelected = if (mins == null) customMode else (!customMode && selectedMinutes == mins)
                tv.isEnabled = enabled
                tv.alpha = if (enabled) 1f else 0.35f
                if (isSelected) {
                    tv.setTextColor(palette.chipSelectedText)
                    tv.background = roundedRect(palette.chipSelectedBg, palette.chipSelectedStroke, dp(1), dpf(14f))
                } else {
                    tv.setTextColor(palette.chipText)
                    tv.background = roundedRect(palette.chipBg, palette.chipStroke, dp(1), dpf(14f))
                }
            }
            customContainer.visibility = if (customMode) View.VISIBLE else View.GONE
        }

        val options: List<Pair<Int?, String>> =
            ModuleConfig.QUICK_DURATIONS_MIN.map { it to s.pickerQuickChip(it) } + (null to s.pickerCustomChip)

        options.forEachIndexed { idx, (mins, label) ->
            val chip = TextView(act).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minHeight = dp(40)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    if (mins == null) {
                        customMode = true
                        customEdit.setText(selectedMinutes.toString())
                        customEdit.setSelection(customEdit.text.length)
                    } else if (mins <= allowedMax) {
                        customMode = false
                        selectedMinutes = mins
                    }
                    refreshChips()
                }
            }
            chipViews.add(mins to chip)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = dp(8)
            }
            chipRow.addView(chip, lp)
        }
        card.addView(chipRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        fun makeStepper(label: String, delta: Int) = TextView(act).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(palette.title)
            gravity = Gravity.CENTER
            minWidth = dp(40)
            minHeight = dp(36)
            background = roundedRect(palette.stepperBg, Color.TRANSPARENT, 0, dpf(10f))
            setOnClickListener {
                val cur = customEdit.text?.toString()?.trim()?.toIntOrNull() ?: selectedMinutes
                val next = (cur + delta).coerceIn(1, allowedMax)
                selectedMinutes = next
                customEdit.setText(next.toString())
                customEdit.setSelection(customEdit.text.length)
            }
        }
        customContainer.addView(makeStepper("-", -1))
        customContainer.addView(customEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        customContainer.addView(TextView(act).apply {
            text = s.pickerCustomUnit
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(palette.quote)
            setPadding(0, 0, dp(10), 0)
        })
        customContainer.addView(makeStepper("+", 1))

        card.addView(customContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(18)
        })
        refreshChips()

        val btnRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val cancelBtn = TextView(act).apply {
            text = s.pickerCancel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.quote)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { dialog.dismiss() }
        }
        val startBtn = TextView(act).apply {
            text = s.pickerStart
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.primaryBtnText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedRect(palette.primaryBtnBg, Color.TRANSPARENT, 0, dpf(20f))
            setPadding(dp(20), dp(10), dp(20), dp(10))
            setOnClickListener {
                val chosen = if (customMode) {
                    (customEdit.text?.toString()?.trim()?.toIntOrNull() ?: selectedMinutes).coerceIn(1, allowedMax)
                } else {
                    selectedMinutes.coerceIn(1, allowedMax)
                }
                dialog.dismiss()
                onStartBrowseRequested(chosen, act)
            }
        }
        btnRow.addView(cancelBtn, wrapLp(rightMargin = dp(8)))
        btnRow.addView(startBtn)
        card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dialogScroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        dialog.setContentView(dialogScroll)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(if (palette.isDark) 0.68f else 0.45f)
            setLayout(computeDialogWidthPx(act, ratio = 0.88f, maxDp = 420), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        try { dialog.show() } catch (t: Throwable) { XLog.e("显示放风选择弹窗失败", t) }
    }

    fun showOrUpdateFloatingPill(activity: Activity?, remainingMs: Long, isFinalCountdown: Boolean) {
        val act = activity ?: return
        if (act.isDestroyed || act.isFinishing) return
        val decor = (try { act.window?.decorView } catch (_: Throwable) { null }) as? ViewGroup ?: return
        try {
            val d = act.resources.displayMetrics.density
            val cfg = HostBridgeClient.config
            val s = HostBridgeClient.resolveStrings(cfg.language)
            var tv = floatingPill
            if (tv == null || tv.parent !== decor) {
                (tv?.parent as? ViewGroup)?.removeView(tv)
                tv = TextView(act).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    setPadding((d * 11).toInt(), (d * 5).toInt(), (d * 11).toInt(), (d * 5).toInt())
                    isClickable = true
                    isFocusable = true
                    syncForceDarkPolicy(this, isDarkPalette = true)
                    setOnClickListener { showEarlyEndDialog(act) }
                }
                val statusBarH = getStatusBarHeight(act, (d * 34).toInt())
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    // 避开 B 站顶部搜索 Toolbar（44dp）与频道 Tab 栏（36dp）
                    topMargin = statusBarH + (d * 88).toInt()
                    rightMargin = (d * 12).toInt()
                }
                decor.addView(tv, lp)
                floatingPill = tv
            }

            if (isFinalCountdown) {
                val sec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                tv.text = s.pillFinalCountdown(sec)
                tv.setTextColor(Color.parseColor("#FFF1F5"))
                tv.background = roundedRect(Color.parseColor("#E0B93B5C"), Color.parseColor("#88F299B4"), (1 * d).toInt(), 16f * d)
            } else if (remainingMs <= ModuleConfig.LAST_MINUTE_PILL_SECONDS * 1000L) {
                val sec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                tv.text = s.pillLastMinute(sec)
                tv.setTextColor(Color.parseColor("#F1F5F9"))
                tv.background = roundedRect(Color.parseColor("#CC14181F"), Color.parseColor("#38FFFFFF"), (1 * d).toInt(), 16f * d)
            } else {
                tv.text = s.pillBrowsing(TimeFormatter.formatCountdown(remainingMs))
                tv.setTextColor(Color.parseColor("#F1F5F9"))
                tv.background = roundedRect(Color.parseColor("#CC14181F"), Color.parseColor("#38FFFFFF"), (1 * d).toInt(), 16f * d)
            }
            tv.bringToFront()
        } catch (_: Throwable) {}
    }

    fun removeFloatingPill() {
        try { floatingPill?.let { (it.parent as? ViewGroup)?.removeView(it) } } catch (_: Throwable) {}
        floatingPill = null
    }

    private fun showEarlyEndDialog(act: Activity) {
        if (act.isDestroyed || act.isFinishing) return
        val cfg = HostBridgeClient.config
        val s = HostBridgeClient.resolveStrings(cfg.language)
        val palette = resolvePalette(act, cfg)
        val d = act.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()
        fun dpf(v: Float): Float = v * d

        val dialog = Dialog(act)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(palette.dialogBg, palette.dialogStroke, dp(1), dpf(24f))
            setPadding(dp(22), dp(20), dp(22), dp(16))
            syncForceDarkPolicy(this, palette.isDark)
        }
        card.addView(TextView(act).apply {
            text = s.earlyEndDialogTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(palette.title)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, wrapLp(bottomMargin = dp(8)))

        val cdText = s.formatDuration(cfg.cooldownMinutes)
        card.addView(TextView(act).apply {
            text = if (cfg.cooldownMinutes > 0) {
                s.earlyEndDialogBodyWithCooldown(cdText)
            } else {
                s.earlyEndDialogBodyNoCooldown
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(palette.quote)
        }, wrapLp(bottomMargin = dp(18)))

        val btnRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val keepBtn = TextView(act).apply {
            text = s.earlyEndKeepBrowsing
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.quote)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { dialog.dismiss() }
        }
        val stopBtn = TextView(act).apply {
            text = s.earlyEndLockNow
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.primaryBtnText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedRect(palette.primaryBtnBg, Color.TRANSPARENT, 0, dpf(20f))
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener {
                dialog.dismiss()
                onEndBrowseEarlyRequested(act)
            }
        }
        btnRow.addView(keepBtn, wrapLp(rightMargin = dp(8)))
        btnRow.addView(stopBtn)
        card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dialogScroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        dialog.setContentView(dialogScroll)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(if (palette.isDark) 0.65f else 0.45f)
            setLayout(computeDialogWidthPx(act, ratio = 0.82f, maxDp = 380), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        try { dialog.show() } catch (_: Throwable) {}
    }

    /** 适配手机竖屏与平板/横屏宽屏：平板端限制弹窗最大宽度，避免被横向过度拉伸。 */
    private fun computeDialogWidthPx(act: Activity, ratio: Float, maxDp: Int): Int {
        val dm = act.resources.displayMetrics
        val proportional = (dm.widthPixels * ratio).toInt()
        val maxPx = (maxDp * dm.density).toInt()
        return minOf(proportional, maxPx).coerceAtLeast(minOf(dm.widthPixels, (280 * dm.density).toInt()))
    }

    private fun getStatusBarHeight(ctx: Context, fallbackPx: Int): Int = try {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else fallbackPx
    } catch (_: Throwable) {
        fallbackPx
    }

    private fun findActivity(c: Context?): Activity? {
        var ctx = c
        var guard = 0
        while (guard < 12) {
            if (ctx is Activity) return ctx
            ctx = (ctx as? ContextWrapper)?.baseContext ?: break
            guard++
        }
        return null
    }

    private fun syncForceDarkPolicy(view: View, isDarkPalette: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                // 深色 AMOLED 配色已自带夜间对比度，禁止系统 Force Dark 二次暗化；浅色模式允许随 OEM 强暗化策略协同适配
                view.isForceDarkAllowed = !isDarkPalette
            } catch (_: Throwable) {}
        }
    }

    private fun roundedRect(fillColor: Int, strokeColor: Int, strokePx: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokePx > 0 && strokeColor != Color.TRANSPARENT) {
                setStroke(strokePx, strokeColor)
            }
        }

    private fun wrapLp(
        topMargin: Int = 0,
        bottomMargin: Int = 0,
        rightMargin: Int = 0
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        this.topMargin = topMargin
        this.bottomMargin = bottomMargin
        this.rightMargin = rightMargin
    }

    private fun toast(context: Context, msg: String) {
        try { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() } catch (_: Throwable) {}
    }

    private data class OverlayHolder(
        val badgeView: TextView,
        val titleView: TextView,
        val quoteView: TextView,
        val statsView: TextView,
        val actionButton: TextView,
        val actionCaption: TextView,
        val footerView: TextView,
        val density: Float,
        var isDark: Boolean,
        var lastStateSig: String? = null,
        var lastBadgeReason: BlockReason? = null,
        var lastIsEnglish: Boolean? = null,
        var ticker: Runnable? = null,
        var tickerRunning: Boolean = false
    )

    companion object {
        private const val TAG_HOLDER = 0x5EED_FACE
    }
}
