package io.github.bilihomehider.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.logic.BiliFeedMatcher
import io.github.bilihomehider.core.logic.BiliSearchHintPolicy
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * 哔哩哔哩（手机版 / 平板 HD 版）搜索栏联想词屏蔽守卫：
 * - 拦截首页顶部搜索栏 @id/expand_search / SwitchTextView(@id/search_text) / TintSwitchTextView 的轮播热搜与 UP 主更新提示词；
 * - 拦截主搜索页 BiliMainSearchActivity 内 SearchView / OgvSearchView#setQueryHint 的联想占位词；
 * - 绝不触碰用户主动输入与搜索结果；关闭开关或暂停总开关时免重启热恢复原始文案。
 */
class BiliSearchBarGuard {

    private val switchTextViews = Collections.newSetFromMap(WeakHashMap<TextView, Boolean>())
    private val mainSearchViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val pendingTextFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()

    fun install(classLoader: ClassLoader) {
        installSwitchTextViewHooks(classLoader, HookAnchors.SWITCH_TEXT_VIEW_CLASS)
        installSwitchTextViewHooks(classLoader, HookAnchors.TINT_SWITCH_TEXT_VIEW_CLASS)
        installSwitchTextViewHooks(classLoader, HookAnchors.TINT_SWITCH_TEXT_VIEW_HD_CLASS)
        installSearchViewHintHooks(classLoader)
    }

    private fun installSwitchTextViewHooks(classLoader: ClassLoader, className: String) {
        val cls = XposedHelpers.findClassIfExists(className, classLoader) ?: return
        try {
            XposedBridge.hookAllConstructors(cls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val tv = param.thisObject as? TextView ?: return
                    registerAndGuardSwitchTextView(tv)
                }
            })

            XposedBridge.hookAllMethods(cls, "onAnimationStart", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val tv = param.thisObject as? TextView ?: return
                    registerAndGuardSwitchTextView(tv)
                    if (!shouldHideNow()) return
                    capturePendingAnimText(tv)
                    replacePendingAnimText(tv, neutralPlaceholder())
                    try { tv.clearAnimation() } catch (_: Throwable) {}
                }
            })

            XposedBridge.hookAllMethods(cls, "onAnimationEnd", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val tv = param.thisObject as? TextView ?: return
                    registerAndGuardSwitchTextView(tv)
                    if (!shouldHideNow()) return
                    capturePendingAnimText(tv)
                    replacePendingAnimText(tv, neutralPlaceholder())
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val tv = param.thisObject as? TextView ?: return
                    if (!shouldHideNow()) return
                    try { tv.clearAnimation() } catch (_: Throwable) {}
                    applyToSwitchTextView(tv)
                }
            })

            // 抗混淆挂接 SwitchTextView / TintSwitchTextView 中所有 (CharSequence[, CharSequence]) -> Unit 轮播更新方法
            // （自动覆盖 HD 2.0.1 的 A1、HD 2.5.1 的 e2 以及未来版本的 ProGuard 重命名）
            try {
                for (m in cls.declaredMethods) {
                    val mods = m.modifiers
                    if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || m.isSynthetic || m.isBridge) continue
                    if (m.returnType != Void.TYPE) continue
                    if (m.name in EXCLUDED_TEXT_METHOD_NAMES) continue
                    val pts = m.parameterTypes
                    if (pts.size !in 1..2 || !pts.all { CharSequence::class.java.isAssignableFrom(it) }) continue
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val tv = param.thisObject as? TextView ?: return
                            registerAndGuardSwitchTextView(tv)
                            val args = param.args ?: return
                            for (i in args.indices) {
                                val cs = args[i] as? CharSequence ?: continue
                                if (!BiliSearchHintPolicy.isNeutralPlaceholder(cs)) {
                                    try { tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, cs.toString()) } catch (_: Throwable) {}
                                }
                                if (shouldHideNow()) {
                                    args[i] = neutralPlaceholder()
                                    if (!BiliSearchHintPolicy.isNeutralPlaceholder(cs)) {
                                        try { tv.setTag(HookAnchors.KEY_SEARCH_TEXT_MASKED, true) } catch (_: Throwable) {}
                                    }
                                } else if (!BiliSearchHintPolicy.isNeutralPlaceholder(cs)) {
                                    try { tv.setTag(HookAnchors.KEY_SEARCH_TEXT_MASKED, null) } catch (_: Throwable) {}
                                }
                            }
                        }
                    })
                }
            } catch (_: Throwable) {}

            XLog.i("已挂搜索栏联想词 Hook: $className")
        } catch (t: Throwable) {
            XLog.d("挂载 $className Hook 失败（已忽略）: ${t.message}")
        }
    }

    private fun installSearchViewHintHooks(classLoader: ClassLoader) {
        val searchViewCls = XposedHelpers.findClassIfExists(HookAnchors.BILI_SEARCH_VIEW_CLASS, classLoader) ?: return
        try {
            XposedBridge.hookAllMethods(searchViewCls, "setQueryHint", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!isMainSearchTarget(view)) return
                    if (view.getTag(HookAnchors.KEY_SEARCH_UPDATING) == true) return

                    synchronized(mainSearchViews) { mainSearchViews.add(view) }
                    val incoming = param.args?.firstOrNull() as? CharSequence
                    if (incoming != null && !BiliSearchHintPolicy.isNeutralPlaceholder(incoming)) {
                        try { view.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, incoming.toString()) } catch (_: Throwable) {}
                    }
                    if (shouldHideNow() && param.args != null && param.args.isNotEmpty()) {
                        param.args[0] = neutralPlaceholder()
                        try { view.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, true) } catch (_: Throwable) {}
                    } else if (incoming != null && !BiliSearchHintPolicy.isNeutralPlaceholder(incoming)) {
                        try { view.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, null) } catch (_: Throwable) {}
                    }
                }
            })
            XLog.i("已挂搜索页输入框提示 Hook: ${HookAnchors.BILI_SEARCH_VIEW_CLASS}#setQueryHint")
        } catch (t: Throwable) {
            XLog.d("挂载 SearchView#setQueryHint Hook 失败（已忽略）: ${t.message}")
        }
    }

    fun syncForActivity(activity: Activity?) {
        val act = activity ?: return
        if (act.isDestroyed || act.isFinishing) return
        val decor = try {
            act.window?.decorView as? ViewGroup
        } catch (_: Throwable) {
            null
        } ?: return

        val actName = act.javaClass.name
        if (BiliFeedMatcher.isMainHostActivityName(actName)) {
            findHomeSearchTextViews(decor, 0)
            syncTracked()
        } else if (BiliSearchHintPolicy.isMainSearchHintTarget(null, actName)) {
            findMainSearchViews(decor, 0)
            syncTracked()
        }
    }

    fun syncTracked() {
        val tvs = try {
            synchronized(switchTextViews) { switchTextViews.toList() }
        } catch (_: Throwable) {
            emptyList()
        }
        for (tv in tvs) {
            applyToSwitchTextView(tv)
        }

        val svs = try {
            synchronized(mainSearchViews) { mainSearchViews.toList() }
        } catch (_: Throwable) {
            emptyList()
        }
        for (sv in svs) {
            applyToMainSearchView(sv)
        }
    }

    private fun registerAndGuardSwitchTextView(tv: TextView) {
        synchronized(switchTextViews) { switchTextViews.add(tv) }
        attachTextWatcherIfNeeded(tv)
        applyToSwitchTextView(tv)
    }

    private fun attachTextWatcherIfNeeded(tv: TextView) {
        if (tv.getTag(HookAnchors.KEY_SEARCH_TEXT_GUARDED) == true) return
        try {
            tv.setTag(HookAnchors.KEY_SEARCH_TEXT_GUARDED, true)
            tv.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (tv.getTag(HookAnchors.KEY_SEARCH_UPDATING) == true) return
                    try {
                        val incoming = s?.toString().orEmpty()
                        val currentHint = tv.hint?.toString().orEmpty()
                        if (!shouldHideNow()) {
                            if (!BiliSearchHintPolicy.isNeutralPlaceholder(incoming)) {
                                tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, incoming)
                                tv.setTag(HookAnchors.KEY_SEARCH_TEXT_MASKED, null)
                            }
                            if (!BiliSearchHintPolicy.isNeutralPlaceholder(currentHint)) {
                                tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_HINT, currentHint)
                                tv.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, null)
                            }
                            return
                        }
                        planAndApplyWidgetUpdate(tv, incoming, currentHint, shouldHide = true)
                    } catch (_: Throwable) {}
                }

                override fun afterTextChanged(s: Editable?) {}
            })
        } catch (_: Throwable) {}
    }

    private fun applyToSwitchTextView(tv: TextView) {
        try {
            val isAnimated = isAnimatedSwitchTextView(tv)
            val hide = shouldHideNow()
            if (hide && isAnimated) {
                capturePendingAnimText(tv)
                replacePendingAnimText(tv, neutralPlaceholder())
            }
            planAndApplyWidgetUpdate(tv, tv.text, tv.hint, shouldHide = hide)
        } catch (_: Throwable) {}
    }

    private fun planAndApplyWidgetUpdate(
        tv: TextView,
        currentText: CharSequence?,
        currentHint: CharSequence?,
        shouldHide: Boolean
    ) {
        if (tv.getTag(HookAnchors.KEY_SEARCH_UPDATING) == true) return
        val update = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = currentText,
            currentHint = currentHint,
            savedOriginalText = tv.getTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT) as? String,
            savedOriginalHint = tv.getTag(HookAnchors.KEY_ORIGINAL_SEARCH_HINT) as? String,
            shouldHide = shouldHide,
            placeholder = neutralPlaceholder(),
            isAnimated = isAnimatedSwitchTextView(tv),
            wasTextMaskedByModule = tv.getTag(HookAnchors.KEY_SEARCH_TEXT_MASKED) == true,
            wasHintMaskedByModule = tv.getTag(HookAnchors.KEY_SEARCH_HINT_MASKED) == true
        )
        update.capturedOriginalText?.let {
            tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, it)
        }
        update.capturedOriginalHint?.let {
            tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_HINT, it)
        }
        tv.setTag(HookAnchors.KEY_SEARCH_TEXT_MASKED, if (update.textMaskedByModule) true else null)
        tv.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, if (update.hintMaskedByModule) true else null)
        applyPlannedWidgetUpdate(tv, update)
    }

    private fun applyPlannedWidgetUpdate(tv: TextView, update: BiliSearchHintPolicy.SearchWidgetUpdate) {
        if (update.newHint == null && update.newText == null) return
        if (tv.getTag(HookAnchors.KEY_SEARCH_UPDATING) == true) return
        tv.setTag(HookAnchors.KEY_SEARCH_UPDATING, true)
        try {
            update.newHint?.let { hint ->
                try { tv.hint = hint } catch (_: Throwable) {}
            }
            update.newText?.let { text ->
                if (update.clearAnimation) {
                    try { tv.clearAnimation() } catch (_: Throwable) {}
                }
                try { tv.text = text } catch (_: Throwable) {}
            }
        } finally {
            tv.setTag(HookAnchors.KEY_SEARCH_UPDATING, null)
        }
    }

    private fun isAnimatedSwitchTextView(tv: TextView): Boolean {
        val cn = tv.javaClass.name
        return cn.endsWith(".SwitchTextView") || cn.endsWith(".TintSwitchTextView")
    }

    private fun applyToMainSearchView(view: View) {
        if (!view.isAttachedToWindow) return
        try {
            val currentHint = try {
                XposedHelpers.callMethod(view, "getQueryHint") as? CharSequence
            } catch (_: Throwable) {
                try {
                    XposedHelpers.getObjectField(view, "mQueryHint") as? CharSequence
                } catch (_: Throwable) {
                    null
                }
            }
            if (currentHint != null && !BiliSearchHintPolicy.isNeutralPlaceholder(currentHint)) {
                view.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, currentHint.toString())
                view.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, null)
            }
            val hide = shouldHideNow()
            val targetHint = if (hide) {
                neutralPlaceholder()
            } else {
                val wasMasked = view.getTag(HookAnchors.KEY_SEARCH_HINT_MASKED) == true
                view.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, null)
                if (!wasMasked || !BiliSearchHintPolicy.isNeutralPlaceholder(currentHint)) return
                (view.getTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT) as? String)?.takeIf { it.isNotEmpty() }
            } ?: return

            if (currentHint?.toString() != targetHint) {
                view.setTag(HookAnchors.KEY_SEARCH_UPDATING, true)
                try {
                    XposedHelpers.callMethod(view, "setQueryHint", targetHint)
                    if (hide) {
                        view.setTag(HookAnchors.KEY_SEARCH_HINT_MASKED, true)
                    }
                } finally {
                    view.setTag(HookAnchors.KEY_SEARCH_UPDATING, null)
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * 动态缓存 SwitchTextView / TintSwitchTextView 自身声明的非静态 CharSequence 字段
     * （自动覆盖 9.21.0 的 a、HD 2.0.1 的 a/m/n、HD 2.5.1 的 g/h 以及后续混淆更名）。
     */
    private fun pendingTextFieldsOf(cls: Class<*>): List<Field> =
        pendingTextFieldsCache.computeIfAbsent(cls) { targetCls ->
            try {
                targetCls.declaredFields
                    .filter { f ->
                        val mods = f.modifiers
                        !Modifier.isStatic(mods) && !f.isSynthetic &&
                            (f.type == CharSequence::class.java || f.type == String::class.java)
                    }
                    .onEach { it.isAccessible = true }
            } catch (_: Throwable) {
                emptyList()
            }
        }

    private fun capturePendingAnimText(tv: TextView) {
        for (field in pendingTextFieldsOf(tv.javaClass)) {
            try {
                val pending = field.get(tv) as? CharSequence
                if (pending != null && !BiliSearchHintPolicy.isNeutralPlaceholder(pending)) {
                    tv.setTag(HookAnchors.KEY_ORIGINAL_SEARCH_TEXT, pending.toString())
                }
            } catch (_: Throwable) {}
        }
    }

    private fun replacePendingAnimText(tv: TextView, placeholder: String) {
        for (field in pendingTextFieldsOf(tv.javaClass)) {
            try {
                val cur = field.get(tv) as? CharSequence ?: continue
                if (cur.toString() != placeholder) {
                    field.set(tv, placeholder)
                    if (!BiliSearchHintPolicy.isNeutralPlaceholder(cur)) {
                        tv.setTag(HookAnchors.KEY_SEARCH_TEXT_MASKED, true)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    companion object {
        private val EXCLUDED_TEXT_METHOD_NAMES = setOf(
            "setText",
            "setHint",
            "setContentDescription",
            "append",
            "setError"
        )
    }

    private fun findHomeSearchTextViews(vg: ViewGroup, depth: Int) {
        if (depth > HookAnchors.MAX_TREE_DEPTH) return
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) ?: continue
            val idName = entryNameOf(c)
            if (c is TextView && BiliSearchHintPolicy.isHomeSearchTextWidget(c.javaClass.name, idName)) {
                registerAndGuardSwitchTextView(c)
            } else if (c is ViewGroup) {
                findHomeSearchTextViews(c, depth + 1)
            }
        }
    }

    private fun findMainSearchViews(vg: ViewGroup, depth: Int) {
        if (depth > HookAnchors.MAX_TREE_DEPTH) return
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) ?: continue
            if (isMainSearchTarget(c)) {
                synchronized(mainSearchViews) { mainSearchViews.add(c) }
            }
            if (c is ViewGroup) {
                findMainSearchViews(c, depth + 1)
            }
        }
    }

    private fun isMainSearchTarget(view: View): Boolean {
        val actName = findActivity(view.context)?.javaClass?.name
        return BiliSearchHintPolicy.isMainSearchHintTarget(view.javaClass.name, actName)
    }

    private fun shouldHideNow(): Boolean =
        BiliSearchHintPolicy.shouldHideSearchHint(HostBridgeClient.config)

    private fun neutralPlaceholder(): String =
        HostBridgeClient.resolveStrings().searchBarPlaceholder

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

    private fun entryNameOf(view: View): String? {
        if (view.id == View.NO_ID) return null
        return try {
            view.resources.getResourceEntryName(view.id)
        } catch (_: Throwable) {
            null
        }
    }
}
