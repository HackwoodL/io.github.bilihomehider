package io.github.bilihomehider.hook

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.logic.BiliBottomBarMatcher
import io.github.bilihomehider.core.logic.BiliFeedMatcher
import io.github.bilihomehider.core.logic.BottomTabKind
import io.github.bilihomehider.core.logic.TabRowMatch
import io.github.bilihomehider.core.model.ModuleConfig
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 哔哩哔哩 v9.21.0 底部导航栏精简守卫：
 * - 精准定位 MainActivityV2 内 com.bilibili.lib.homepage.widget.TabHost(@id/bottom_navigation) 及其内部 LinearLayout(@id/container)；
 * - 按需隐藏「会员购」「+ 发布」「关注 / 动态」入口，永远保留「首页」与「我的」，关闭开关后热恢复原状；
 * - 若隐藏了当前正处于选中状态的 Tab，自动调用 setCurrentItem(homeIndex) 切回首页，避免停留在已隐藏的入口；
 * - 同时监听 TabHost#setCurrentItem、TabHost$a#onClick 与 TabHost$g（OnSelectChangedListener），
 *   向 BiliFeedGuard 实时报告当前是否处于底栏「首页」以驱动焦点门控静音。
 */
class BiliBottomBarGuard {

    var onTabSelectionChanged: ((selectedHome: Boolean) -> Unit)? = null

    @Volatile private var cachedActivityRef: WeakReference<Activity>? = null
    @Volatile private var cachedTabHostRef: WeakReference<ViewGroup>? = null
    @Volatile private var cachedHomeIndex: Int = 0
    private val hookedListenerClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    private data class TabModelInfo(
        val tabId: String? = null,
        val labelText: String? = null,
        val tabUri: String? = null,
        val isPublishFlag: Boolean = false
    )

    fun install(classLoader: ClassLoader) {
        val tabHostCls = XposedHelpers.findClassIfExists(HookAnchors.TAB_HOST_CLASS, classLoader)
        if (tabHostCls != null) {
            try {
                XposedBridge.hookAllMethods(tabHostCls, "setCurrentItem", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val host = param.thisObject as? ViewGroup ?: return
                            cachedTabHostRef = WeakReference(host)
                            notifySelectionFromHost(host)
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(tabHostCls, "setTabs", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val host = param.thisObject as? ViewGroup ?: return
                            cachedTabHostRef = WeakReference(host)
                            attachGuardListenerIfNeeded(host)
                            hookExistingSelectListenerIfNeeded(host)
                            host.post { applyToTabHost(host, HostBridgeClient.config) }
                        } catch (_: Throwable) {}
                    }
                })
                XposedBridge.hookAllMethods(tabHostCls, "setOnSelectChangedListener", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val host = param.thisObject as? ViewGroup
                            if (host != null) cachedTabHostRef = WeakReference(host)
                            val listener = param.args?.firstOrNull()
                            if (listener != null) {
                                hookSelectListenerClassIfNeeded(listener.javaClass)
                            }
                        } catch (_: Throwable) {}
                    }
                })
                XLog.i("已挂底栏 TabHost Hook: setCurrentItem / setTabs / setOnSelectChangedListener")
            } catch (t: Throwable) {
                XLog.e("挂载 TabHost Hook 失败（已忽略）", t)
            }
        }

        // B 站 v9.21.0 用户点击底栏 Tab 走 TabHost$a#onClick（不经 setCurrentItem），额外挂接以双保险捕获手动切换
        val clickListenerCls = XposedHelpers.findClassIfExists(HookAnchors.TAB_HOST_CLICK_LISTENER_CLASS, classLoader)
        if (clickListenerCls != null) {
            try {
                XposedBridge.hookAllMethods(clickListenerCls, "onClick", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val listener = param.thisObject ?: return
                            val host = extractHostFromClickListener(listener) ?: cachedTabHostRef?.get() ?: return
                            cachedTabHostRef = WeakReference(host)
                            notifySelectionFromHost(host)
                        } catch (_: Throwable) {}
                    }
                })
                XLog.i("已挂底栏点击 Hook: TabHost\$a#onClick")
            } catch (t: Throwable) {
                XLog.d("挂载 TabHost\$a#onClick 失败（已由 OnSelectChangedListener 兜底）: ${t.message}")
            }
        }
    }

    fun syncForActivity(activity: Activity?) {
        val act = activity ?: return
        if (act.isDestroyed || act.isFinishing) return
        if (!BiliFeedMatcher.isMainHostActivityName(act.javaClass.name)) return

        val tabHost = resolveTabHost(act) ?: return
        attachGuardListenerIfNeeded(tabHost)
        hookExistingSelectListenerIfNeeded(tabHost)
        applyToTabHost(tabHost, HostBridgeClient.config)
    }

    fun syncTracked() {
        val cachedHost = cachedTabHostRef?.get()
        if (cachedHost != null && cachedHost.isAttachedToWindow) {
            hookExistingSelectListenerIfNeeded(cachedHost)
            applyToTabHost(cachedHost, HostBridgeClient.config)
            return
        }
        syncForActivity(cachedActivityRef?.get())
    }

    /** 当前底部导航栏是否选中「首页」（用于焦点门控音频静音） */
    fun isHomeTabSelected(activity: Activity? = null): Boolean {
        val host = cachedTabHostRef?.get()?.takeIf { it.isAttachedToWindow }
            ?: activity?.let { resolveTabHost(it) }
            ?: return true
        val cur = currentItemOf(host) ?: return true
        return cur == cachedHomeIndex
    }

    /** 返回当前底部横向 TabHost 在屏幕中的顶部坐标，供遮罩做光学垂直居中补偿；侧边栏或竖向导航返回 null */
    fun getVisibleBottomNavTopOnScreen(): Int? {
        val host = cachedTabHostRef?.get()?.takeIf { it.isAttachedToWindow && it.visibility == View.VISIBLE } ?: return null
        val row = findTabRowContainer(host) ?: host
        return try {
            val w = row.width
            val h = row.height
            if (w <= 0 || h <= 0 || h > w) return null
            val loc = IntArray(2)
            row.getLocationOnScreen(loc)
            val screenH = host.resources.displayMetrics.heightPixels
            if (loc[1] > screenH / 2) loc[1] else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveTabHost(activity: Activity): ViewGroup? {
        val cachedAct = cachedActivityRef?.get()
        val cachedHost = cachedTabHostRef?.get()
        if (cachedAct === activity && cachedHost != null && cachedHost.isAttachedToWindow) {
            return cachedHost
        }
        val decor = try {
            activity.window?.decorView as? ViewGroup
        } catch (_: Throwable) {
            null
        } ?: return null

        val found = findTabHostInTree(decor, 0) ?: return null
        cachedActivityRef = WeakReference(activity)
        cachedTabHostRef = WeakReference(found)
        return found
    }

    private fun findTabHostInTree(vg: ViewGroup, depth: Int): ViewGroup? {
        if (depth > HookAnchors.MAX_TREE_DEPTH) return null
        if (BiliBottomBarMatcher.isBottomBarHost(vg.javaClass.name) || entryNameOf(vg) == "bottom_navigation") {
            return vg
        }
        for (i in 0 until vg.childCount) {
            val child = vg.getChildAt(i) as? ViewGroup ?: continue
            val hit = findTabHostInTree(child, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    /**
     * 在 TabHost 内部定位承载各 Tab 项的容器（手机版为横向 LinearLayout @id/container，平板 HD 横屏侧栏可为竖向）。
     */
    private fun findTabRowContainer(tabHost: ViewGroup, expectedTabCount: Int? = null): ViewGroup? {
        val byId = findByEntryName(tabHost, "container", 0) as? ViewGroup
        if (byId != null && byId.childCount in 2..8) {
            return byId
        }
        // 兜底：缺少 @id/container 时查找承载 3..8 个 Tab 项的 LinearLayout（兼容横向底栏与竖向侧栏）
        return findTabRowFallback(tabHost, 0, expectedTabCount)
    }

    private fun findByEntryName(vg: ViewGroup, targetName: String, depth: Int): View? {
        if (depth > 8) return null
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) ?: continue
            if (entryNameOf(c) == targetName) return c
            if (c is ViewGroup) {
                val hit = findByEntryName(c, targetName, depth + 1)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun findTabRowFallback(vg: ViewGroup, depth: Int, expectedTabCount: Int? = null): ViewGroup? =
        findTabRowFallbackMatch(vg, depth, expectedTabCount)?.first

    private fun findTabRowFallbackMatch(
        vg: ViewGroup,
        depth: Int,
        expectedTabCount: Int?
    ): Pair<ViewGroup, BiliBottomBarMatcher.TabRowCandidateScore>? {
        if (depth > 8) return null
        var best: Pair<ViewGroup, BiliBottomBarMatcher.TabRowCandidateScore>? = null
        if (vg is LinearLayout) {
            val score = evaluateTabRow(vg, depth, expectedTabCount)
            if (score.match != TabRowMatch.NONE) {
                best = vg to score
            }
        }
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i) as? ViewGroup ?: continue
            val childMatch = findTabRowFallbackMatch(c, depth + 1, expectedTabCount) ?: continue
            if (BiliBottomBarMatcher.isBetterTabRowCandidate(childMatch.second, best?.second)) {
                best = childMatch
            }
        }
        return best
    }

    private fun evaluateTabRow(
        ll: LinearLayout,
        depth: Int,
        expectedTabCount: Int?
    ): BiliBottomBarMatcher.TabRowCandidateScore {
        val count = ll.childCount
        if (count !in 3..8) {
            return BiliBottomBarMatcher.TabRowCandidateScore(TabRowMatch.NONE, 0, count, depth)
        }
        var viewGroupCount = 0
        val distinctKinds = HashSet<BottomTabKind>(count)
        for (i in 0 until count) {
            val child = ll.getChildAt(i) ?: continue
            if (child is ViewGroup) viewGroupCount++
            val kind = BiliBottomBarMatcher.classifyTab(
                tabId = null,
                contentDesc = child.contentDescription?.toString(),
                labelText = extractVisibleTabTitle(child, isRoot = true),
                hasVisiblePublishIcon = hasVisiblePublishView(child, 0)
            )
            if (kind != BottomTabKind.OTHER) distinctKinds.add(kind)
        }
        val match = BiliBottomBarMatcher.evaluateTabRowCandidate(count, viewGroupCount, distinctKinds.size)
        return BiliBottomBarMatcher.TabRowCandidateScore(
            match = match,
            distinctKnownTabCount = distinctKinds.size,
            childCount = count,
            depth = depth,
            matchesExpectedCount = expectedTabCount != null && count == expectedTabCount
        )
    }

    private fun attachGuardListenerIfNeeded(tabHost: ViewGroup) {
        if (tabHost.getTag(HookAnchors.KEY_BOTTOM_BAR_GUARDED) == true) return
        try {
            tabHost.setTag(HookAnchors.KEY_BOTTOM_BAR_GUARDED, true)
            tabHost.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val host = v as? ViewGroup ?: return@addOnLayoutChangeListener
                applyToTabHost(host, HostBridgeClient.config)
            }
        } catch (_: Throwable) {}
    }

    private fun notifySelectionFromHost(host: ViewGroup?) {
        val h = host ?: return
        val cur = currentItemOf(h) ?: return
        onTabSelectionChanged?.invoke(cur == cachedHomeIndex)
    }

    private fun hookExistingSelectListenerIfNeeded(tabHost: ViewGroup) {
        try {
            val listener = XposedHelpers.callMethod(tabHost, "getSelectChangedListener") ?: return
            hookSelectListenerClassIfNeeded(listener.javaClass)
        } catch (_: Throwable) {}
    }

    private fun hookSelectListenerClassIfNeeded(listenerClass: Class<*>) {
        if (!hookedListenerClasses.add(listenerClass)) return
        try {
            for (m in listenerClass.declaredMethods) {
                val mods = m.modifiers
                if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || m.isSynthetic || m.isBridge) continue
                if (m.name in setOf("equals", "hashCode", "toString")) continue
                XposedBridge.hookMethod(m, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            notifySelectionFromHost(cachedTabHostRef?.get())
                        } catch (_: Throwable) {}
                    }
                })
            }
            XLog.i("已挂底栏选中监听 Hook: ${listenerClass.name}")
        } catch (t: Throwable) {
            XLog.d("挂载底栏选中监听失败（已忽略）: ${t.message}")
        }
    }

    private fun extractHostFromClickListener(listener: Any): ViewGroup? {
        return try {
            for (f in listener.javaClass.declaredFields) {
                f.isAccessible = true
                val v = f.get(listener) as? ViewGroup ?: continue
                if (BiliBottomBarMatcher.isBottomBarHost(v.javaClass.name)) return v
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyToTabHost(tabHost: ViewGroup, config: ModuleConfig) {
        val tabModels = extractTabModels(tabHost)
        val row = findTabRowContainer(
            tabHost = tabHost,
            expectedTabCount = tabModels.size.takeIf { it in 2..8 }
        ) ?: return
        val currentIdx = currentItemOf(tabHost)

        var homeIndex = 0
        val kinds = ArrayList<BottomTabKind>(row.childCount)
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            val model = tabModels.getOrNull(i)
            val desc = child?.contentDescription?.toString()
            val label = child?.let { extractVisibleTabTitle(it, isRoot = true) } ?: model?.labelText
            val hasVisiblePublish = child?.let { hasVisiblePublishView(it, 0) } == true
            var kind = BiliBottomBarMatcher.classifyTab(
                tabId = model?.tabId,
                contentDesc = desc,
                labelText = label,
                hasVisiblePublishIcon = hasVisiblePublish,
                tabUri = model?.tabUri,
                isPublishModelFlag = model?.isPublishFlag == true
            )
            if (kind == BottomTabKind.OTHER && child != null) {
                kind = (child.getTag(HookAnchors.KEY_TAB_KIND) as? BottomTabKind) ?: BottomTabKind.OTHER
            } else if (kind != BottomTabKind.OTHER && child != null) {
                try { child.setTag(HookAnchors.KEY_TAB_KIND, kind) } catch (_: Throwable) {}
            }
            if (kind == BottomTabKind.HOME) homeIndex = i
            kinds.add(kind)
        }
        cachedHomeIndex = homeIndex

        var anyChanged = false
        var hidingCurrentTab = false

        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i) ?: continue
            val kind = kinds[i]
            val wasHiddenByModule = child.getTag(HookAnchors.KEY_HIDDEN_BY_MODULE) == true

            if (kind == BottomTabKind.HOME || kind == BottomTabKind.MINE || kind == BottomTabKind.OTHER) {
                if (wasHiddenByModule) {
                    child.setTag(HookAnchors.KEY_HIDDEN_BY_MODULE, null)
                    child.visibility = View.VISIBLE
                    child.isClickable = true
                    child.isEnabled = true
                    anyChanged = true
                }
                continue
            }

            val shouldHide = BiliBottomBarMatcher.shouldHideTab(kind, config)
            if (shouldHide) {
                if (child.isSelected || currentIdx == i) {
                    hidingCurrentTab = true
                }
                if (child.visibility != View.GONE) {
                    child.setTag(HookAnchors.KEY_HIDDEN_BY_MODULE, true)
                    child.visibility = View.GONE
                    anyChanged = true
                } else if (!wasHiddenByModule) {
                    child.setTag(HookAnchors.KEY_HIDDEN_BY_MODULE, true)
                }
                if (child.isClickable) child.isClickable = false
                if (child.isEnabled) child.isEnabled = false
            } else if (wasHiddenByModule) {
                child.setTag(HookAnchors.KEY_HIDDEN_BY_MODULE, null)
                if (child.visibility != View.VISIBLE) {
                    child.visibility = View.VISIBLE
                    anyChanged = true
                }
                if (!child.isClickable) child.isClickable = true
                if (!child.isEnabled) child.isEnabled = true
            }
        }

        if (hidingCurrentTab) {
            val switchAction = Runnable {
                try {
                    if (currentItemOf(tabHost) != homeIndex) {
                        XposedHelpers.callMethod(tabHost, "setCurrentItem", homeIndex)
                        onTabSelectionChanged?.invoke(true)
                        XLog.i("当前选中的底栏入口已被隐藏，已自动切回首页 index=$homeIndex")
                    }
                } catch (t: Throwable) {
                    XLog.d("切回首页 Tab 失败（已忽略）: ${t.message}")
                }
            }
            if (tabHost.isInLayout) {
                tabHost.post(switchAction)
            } else {
                switchAction.run()
            }
        }

        if (anyChanged) {
            try {
                row.requestLayout()
                tabHost.requestLayout()
            } catch (_: Throwable) {}
            if (config.diagnosticEnabled) {
                XLog.i("底栏状态已更新 kinds=$kinds hideMall=${config.hideMallTab} hidePublish=${config.hidePublishButton} hideDynamic=${config.hideDynamicTab}")
            }
        }
    }

    private fun currentItemOf(tabHost: ViewGroup): Int? = try {
        XposedHelpers.callMethod(tabHost, "getCurrentItem") as? Int
    } catch (_: Throwable) {
        null
    }

    private fun extractTabModels(tabHost: ViewGroup): List<TabModelInfo> {
        return try {
            val list = XposedHelpers.callMethod(tabHost, "getTabs") as? List<*> ?: return emptyList()
            list.map { item -> extractTabInfoFromModel(item) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * 兼容提取 Tab 模型信息：
     * - 手机版 v9.21.0 TabHost$h：b(标题)、f/g(tab_id)、k(路由 URI)、r(Boolean isPublish)
     * - 平板 HD 版 v2.0.1 TabHost$i：b(标题)、f(tab_id)、j(路由 URI)、q(Boolean isPublish；r 为 Int)
     */
    private fun extractTabInfoFromModel(item: Any?): TabModelInfo {
        if (item == null) return TabModelInfo()

        val isPublish = readExactBooleanField(item, "r")
            ?: readExactBooleanField(item, "q")
            ?: false

        val label = readStringField(item, listOf("b", "title", "name", "label"))
        val uri = readUriStringField(item, listOf("k", "j", "uri", "url", "scheme"))

        var tabId: String? = null
        for (fieldName in listOf("tabId", "tab_id", "mTabId", "f", "g", "id")) {
            val v = readStringField(item, listOf(fieldName)) ?: continue
            if (v.equals("home", true) ||
                v.equals("dynamic", true) ||
                v.equals("mine", true) ||
                v.contains("mall", true) ||
                v.contains("publish", true) ||
                v.contains("vip", true) ||
                v.contains("follow", true)
            ) {
                tabId = v
                break
            }
        }

        return TabModelInfo(
            tabId = tabId,
            labelText = label,
            tabUri = uri,
            isPublishFlag = isPublish
        )
    }

    private fun readExactBooleanField(obj: Any, name: String): Boolean? = try {
        var cls: Class<*>? = obj.javaClass
        var found: Boolean? = null
        while (cls != null && cls != Any::class.java) {
            try {
                val f = cls.getDeclaredField(name)
                if (f.type == Boolean::class.javaPrimitiveType || f.type == Boolean::class.javaObjectType) {
                    f.isAccessible = true
                    found = f.get(obj) as? Boolean
                }
                break
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        found
    } catch (_: Throwable) {
        null
    }

    private fun readUriStringField(obj: Any, names: List<String>): String? {
        val candidates = names.mapNotNull { name -> readStringField(obj, listOf(name)) }
        return BiliBottomBarMatcher.selectRouteUri(candidates)
    }

    private fun readStringField(obj: Any, names: List<String>): String? {
        for (name in names) {
            try {
                val v = XposedHelpers.getObjectField(obj, name) as? String
                if (!v.isNullOrBlank()) return v.trim()
            } catch (_: Throwable) {}
        }
        return null
    }

    /**
     * 实机核验：5 个底栏 Tab 内均存在 @id/home_publish_icon（HomeTabPublishView），
     * 但仅「+ 发布」按钮的该视图自身 visibility 为 VISIBLE，其余 4 个均为 GONE。
     * 注意 depth == 0 是 Tab 容器本身（可能已被模块设为 GONE），忽略其自身可见性以便关闭开关时正确还原。
     */
    private fun hasVisiblePublishView(view: View, depth: Int): Boolean {
        if (depth > 8) return false
        if (depth > 0) {
            if (view.visibility != View.VISIBLE) return false
            val idName = entryNameOf(view)
            if (idName == "home_publish_icon" || view.javaClass.simpleName == "HomeTabPublishView") {
                return true
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val c = view.getChildAt(i) ?: continue
                if (hasVisiblePublishView(c, depth + 1)) return true
            }
        }
        return false
    }

    private fun extractVisibleTabTitle(view: View, isRoot: Boolean = false): String? {
        if (!isRoot && view.visibility != View.VISIBLE) return null
        if (view is TextView) {
            val idName = entryNameOf(view)
            val clsLower = view.javaClass.simpleName.lowercase()
            if (idName != "bili_badge_view" && !clsLower.contains("badge")) {
                return view.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
            return null
        }
        if (view is ViewGroup) {
            // 优先匹配 @id/tab_text
            for (i in 0 until view.childCount) {
                val c = view.getChildAt(i) ?: continue
                if (c.visibility == View.VISIBLE && c is TextView && entryNameOf(c) == "tab_text") {
                    return c.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }
            }
            for (i in 0 until view.childCount) {
                val c = view.getChildAt(i) ?: continue
                val t = extractVisibleTabTitle(c, isRoot = false)
                if (t != null) return t
            }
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
