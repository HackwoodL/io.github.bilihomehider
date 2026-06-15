package io.github.bilihomehider

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * ============================================================================
 *  模块主入口（经典 Xposed API：IXposedHookLoadPackage）
 * ============================================================================
 *
 *  安全设计：
 *    - 只做 View 层隐藏，绝不 Hook 网络、签名、埋点、登录、Native。
 *    - 只在 packageName == tv.danmaku.bili 时生效，其它进程立即 return。
 *    - 全程 try-catch 兜底，定位失败就静默跳过，绝不让 B 站崩溃。
 */
class HookEntry : IXposedHookLoadPackage {

    private companion object {
        const val HINT_TAG = "bili_home_hider_hint"
        // 一个稳定的 tag key id（必须 > 0x00FFFFFF，否则 setTag 会抛异常），避免重复挂监听。
        const val LISTENER_TAG_KEY = 0x7F0B1110
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != Config.TARGET_PACKAGE) return

        try {
            XLog.d("B 站进程加载完成，开始安装 Hook。process=${lpparam.processName}")
            installFragmentHook(lpparam)
        } catch (t: Throwable) {
            XLog.e("安装 Hook 失败（已忽略，不影响 App）", t)
        }
    }

    private fun installFragmentHook(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        for (clazzName in Config.FRAGMENT_BASE_CLASSES) {
            val fragClass = XposedHelpers.findClassIfExists(clazzName, cl) ?: continue
            for (method in Config.FRAGMENT_LIFECYCLE_METHODS) {
                try {
                    XposedBridge.hookAllMethods(fragClass, method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                onFragmentLifecycle(param.thisObject)
                            } catch (t: Throwable) {
                                XLog.e("Fragment 回调处理异常（已忽略）", t)
                            }
                        }
                    })
                    XLog.d("已挂 Hook: $clazzName#$method")
                } catch (t: Throwable) {
                    XLog.e("挂 $clazzName#$method 失败（已忽略）", t)
                }
            }
        }
    }

    private fun onFragmentLifecycle(fragment: Any?) {
        if (fragment == null) return
        if (!Prefs.isEnabled()) return

        val root = try {
            XposedHelpers.callMethod(fragment, "getView") as? View
        } catch (t: Throwable) {
            null
        } ?: return

        val fragName = fragment.javaClass.name
        val fragLower = fragName.lowercase()

        // 路径①（强）：父 Fragment 链里含首页容器 → 它是首页子标签内容，一律隐藏
        val underHome = if (Config.HIDE_ALL_HOME_SUBTABS) isUnderHomeContainer(fragment) else false

        // 路径②（备用）：自身类名命中推荐流关键字，且不在黑名单里
        val selfMatched = Config.HOME_FEED_FRAGMENT_KEYWORDS.any { fragLower.contains(it) }
        val excluded = Config.EXCLUDE_FRAGMENT_KEYWORDS.any { fragLower.contains(it) }

        if (Config.DIAGNOSTIC) {
            val hasRv = containsRecyclerView(root, 0)
            if (hasRv || selfMatched || underHome) {
                XLog.d("候选: frag=$fragName underHome=$underHome selfMatched=$selfMatched excluded=$excluded hasRV=$hasRv")
            }
        }

        val shouldHide = underHome || (selfMatched && !excluded)
        if (!shouldHide) return

        // 立即隐藏一次
        hideFeedsIn(root, fragName, underHome)

        // ★ 关键：挂一个持续生效的布局监听器。
        // 直播/热门等子页下拉刷新时会重建/新增 RecyclerView，但不触发 Fragment 生命周期，
        // 所以必须在每次布局变化时重新隐藏，否则刷新后内容会“漏”出来。
        attachPersistentHider(root, fragName, underHome)
    }

    /** 在 root 子树里找到所有信息流 RecyclerView 并隐藏 */
    private fun hideFeedsIn(root: View, fragName: String, underHome: Boolean) {
        val list = ArrayList<View>()
        collectRecyclers(root, 0, list)
        if (list.isEmpty()) return
        for (rv in list) {
            hideView(rv)
            if (Config.SHOW_HINT) addHint(rv)
        }
    }

    /**
     * 给 Fragment 根视图挂 OnGlobalLayoutListener，使隐藏“持续生效”。
     * 用 tag 去重，避免同一个 root 重复挂监听。监听器只读视图、只设 GONE，开销极小。
     */
    private fun attachPersistentHider(root: View, fragName: String, underHome: Boolean) {
        try {
            if (root.getTag(LISTENER_TAG_KEY) != null) return // 已挂过
            val vto = root.viewTreeObserver ?: return
            val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
                try {
                    if (!Prefs.isEnabled()) return@OnGlobalLayoutListener
                    hideFeedsIn(root, fragName, underHome)
                } catch (_: Throwable) { }
            }
            vto.addOnGlobalLayoutListener(listener)
            root.setTag(LISTENER_TAG_KEY, listener)
            XLog.d("已挂持续隐藏监听 @ frag=$fragName (underHome=$underHome)")
        } catch (t: Throwable) {
            XLog.e("挂持续监听失败（已忽略）", t)
        }
    }

    /**
     * 沿「父 Fragment 链」向上查找，判断当前 Fragment 是否位于首页容器
     * （HomeFragmentV2）之下。是 → 它是首页子标签（推荐/直播/热门/分区…）。
     */
    private fun isUnderHomeContainer(fragment: Any): Boolean {
        var f: Any? = try {
            XposedHelpers.callMethod(fragment, "getParentFragment")
        } catch (_: Throwable) {
            null
        }
        var guard = 0
        while (f != null && guard < 20) {
            guard++
            val n = f.javaClass.name.lowercase()
            if (Config.HOME_CONTAINER_KEYWORDS.any { n.contains(it) }) return true
            f = try {
                XposedHelpers.callMethod(f, "getParentFragment")
            } catch (_: Throwable) {
                null
            }
        }
        return false
    }

    /** 递归判断子树里是否存在 RecyclerView */
    private fun containsRecyclerView(v: View, depth: Int): Boolean {
        if (depth > Config.MAX_TREE_DEPTH) return false
        if (v.javaClass.name.contains(Config.RECYCLERVIEW_KEYWORD)) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = try { v.getChildAt(i) } catch (_: Throwable) { null } ?: continue
                if (containsRecyclerView(c, depth + 1)) return true
            }
        }
        return false
    }

    /** 递归收集子树里的 RecyclerView（命中后不再深入其内部） */
    private fun collectRecyclers(v: View, depth: Int, out: MutableList<View>) {
        if (depth > Config.MAX_TREE_DEPTH) return
        if (v.javaClass.name.contains(Config.RECYCLERVIEW_KEYWORD)) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = try { v.getChildAt(i) } catch (_: Throwable) { null } ?: continue
                collectRecyclers(c, depth + 1, out)
            }
        }
    }

    /** 把 View 设为 GONE，并在随后几帧重复设置，防止数据回来后又显示 */
    private fun hideView(v: View) {
        val apply = Runnable {
            try {
                if (v.visibility != View.GONE) v.visibility = View.GONE
            } catch (_: Throwable) { }
        }
        apply.run()
        try {
            v.post(apply)
            v.postDelayed(apply, 300)
            v.postDelayed(apply, 800)
        } catch (_: Throwable) { }
    }

    private fun addHint(feedView: View) {
        try {
            val parent = feedView.parent as? ViewGroup ?: return
            if (parent.findViewWithTag<View>(HINT_TAG) != null) return
            val tv = TextView(parent.context).apply {
                text = Config.HINT_TEXT
                tag = HINT_TAG
                gravity = Gravity.CENTER
                textSize = 16f
                setPadding(48, 160, 48, 48)
            }
            parent.addView(
                tv,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } catch (t: Throwable) {
            XLog.e("添加提示失败（已忽略）", t)
        }
    }

    private fun boundsOf(v: View): String {
        return try {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            "[${loc[0]},${loc[1]}][${loc[0] + v.width},${loc[1] + v.height}]"
        } catch (_: Throwable) {
            "?"
        }
    }
}
