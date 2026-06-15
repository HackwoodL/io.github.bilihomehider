package io.github.bilihomehider

/**
 * ============================================================================
 *  集中配置区 —— B 站更新 / 改版导致失效时，几乎只需要改这个文件。
 * ============================================================================
 *
 *  小红书那套经验在这同样适用：类名/方法名会被混淆，但有稳定锚点：
 *    - androidx 的 RecyclerView / GridLayoutManager / StaggeredGridLayoutManager；
 *    - B 站首页“推荐”信息流框架内部代号叫 **Pegasus**，
 *      其 Fragment / 类名常带 `pegasus` / `index` / `feed`，这是很强的锚点。
 *
 *  策略：在“首页推荐”相关 Fragment 里，找到信息流 RecyclerView 并 setVisibility(GONE)。
 *  搜索、分区、动态、我的、视频详情都不受影响。
 */
object Config {

    /** 目标包名：哔哩哔哩正式版。只有它才会触发 Hook。 */
    const val TARGET_PACKAGE = "tv.danmaku.bili"

    // ---------- 开关用的 SharedPreferences ----------
    const val PREFS_NAME = "bili_home_hider_prefs"
    const val KEY_ENABLED = "hide_home_enabled"
    const val DEFAULT_ENABLED = true

    /** logcat 日志 TAG（仅写 logcat，绝不写文件、绝不联网） */
    const val LOG_TAG = "BiliHomeHider"

    // ========================================================================
    //  主策略：按“首页推荐 Fragment 类名关键字”定位，然后隐藏其内的信息流 RecyclerView
    // ========================================================================

    /** 是否启用结构化识别（主策略，默认开） */
    const val USE_STRUCTURAL = true

    /**
     * 【更强策略】首页容器 Fragment 类名关键字。
     * 实测 B 站首页容器是 tv.danmaku.bili.ui.main2.HomeFragmentV2，
     * 它下面用 ViewPager 挂着所有子标签（推荐/直播/热门/动画/影视…）。
     * 只要某个 Fragment 的「父 Fragment 链」里含有这里的关键字，
     * 就认为它是首页子标签内容 → 全部隐藏。
     * 这样无论 B 站以后怎么增删子标签，都能一并屏蔽，且不会误伤底部「动态/我的」。
     */
    val HOME_CONTAINER_KEYWORDS = listOf(
        "main2.homefragment",   // tv.danmaku.bili.ui.main2.HomeFragmentV2
        "homefragmentv2"
    )

    /**
     * 是否隐藏首页容器下的“全部”子标签内容（直播/热门/动画…）。
     * true  = 屏蔽整个首页（推荐+直播+热门+所有分区），把 B 站当纯搜索工具（你的需求）。
     * false = 只屏蔽下面 HOME_FEED_FRAGMENT_KEYWORDS 命中的（如仅推荐）。
     */
    const val HIDE_ALL_HOME_SUBTABS = true

    /**
     * 【主策略锚点·备用】首页推荐信息流 Fragment 类名关键字（小写做 contains 匹配）。
     * 当上面的“父 Fragment 链”检测失败时，靠这个直接命中。
     */
    val HOME_FEED_FRAGMENT_KEYWORDS = listOf(
        "pegasus",          // com.bilibili.pegasus.* —— B 站推荐流框架
        "promo.index",
        "indexfeed",
        "feedindex"
    )

    /**
     * 防误伤的“黑名单”关键字：仅作用于上面的“备用关键字”路径。
     * “父 Fragment 链”命中首页容器的内容不受此黑名单影响（首页内容一律屏蔽）。
     */
    val EXCLUDE_FRAGMENT_KEYWORDS = listOf(
        "search",      // 搜索结果
        "dynamic",     // 动态（底部独立 Tab）
        "history",     // 历史
        "favorite",    // 收藏
        "space",       // 个人空间
        "reply",       // 评论
        "detail"       // 视频详情
    )

    /** RecyclerView 类名关键字（androidx，不被混淆） */
    const val RECYCLERVIEW_KEYWORD = "RecyclerView"

    /** 遍历视图树的最大深度 */
    const val MAX_TREE_DEPTH = 40

    /**
     * 诊断模式：把扫描到的 RecyclerView、所属 Fragment 类名、bounds 打到 logcat，
     * 用来在新版本上确认判据是否正确。平时建议关（false）。
     * 适配时打开：adb logcat -s BiliHomeHider
     */
    const val DIAGNOSTIC = false

    /**
     * 用来挂生命周期 Hook 的 Fragment 基类候选。
     * B 站可能用 androidx.fragment.app.Fragment，也可能用自家基类（被混淆）。
     */
    val FRAGMENT_BASE_CLASSES = listOf(
        "androidx.fragment.app.Fragment"
    )

    /** 在哪些生命周期回调后尝试隐藏 */
    val FRAGMENT_LIFECYCLE_METHODS = listOf(
        "onResume",
        "onViewCreated"
    )

    // ---------- 隐藏后的占位提示 ----------
    const val SHOW_HINT = true
    const val HINT_TEXT = "首页推荐已屏蔽，请使用顶部搜索 🔍"
}
