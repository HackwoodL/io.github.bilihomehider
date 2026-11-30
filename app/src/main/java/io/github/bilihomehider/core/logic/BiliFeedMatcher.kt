package io.github.bilihomehider.core.logic

/**
 * 纯 Kotlin 的哔哩哔哩 Fragment 分类与安全白名单规则引擎。
 *
 * 基于哔哩哔哩 v9.21.0 实机验证的 Fragment 层级设计：
 * - MainActivityV2 -> MainFragment -> HomeFragmentV2（外壳容器，绝不直接遮盖，确保顶栏搜索、频道 Tab 与底栏 100% 可用）
 * - HomeFragmentV2 下 6 个直接子分区统一屏蔽：
 *   1. 直播 LiveTabFragment（内嵌 LiveHomeFragment / LiveVideoFeedFragment）
 *   2. 推荐 PegasusFragment（内嵌 PlayerFragment）
 *   3. 热门 IndexHotFragment / IndexHotFragmentV2
 *   4. 动画 & 5. 影视 BangumiHomeFlowFragmentV5
 *   6. 活动页 EventTopicHomeFragment（包名含 following，故优先按父级 HomeFragmentV2 识别）
 * - 严格保留动态（FollowingHomeFragment）、搜索、视频详情、番剧详情、直播间、私信、收藏、历史与个人主页。
 */
object BiliFeedMatcher {

    data class FeedRule(
        val keyword: String,
        val feedKey: String,
        val label: String
    )

    sealed interface MatchResult {
        /** 首页直接子分区（需挂载遮罩并隐藏内容视图） */
        data class Feed(val feedKey: String, val label: String) : MatchResult
        /** 首页子分区内部嵌套的子 Fragment（如 Pegasus 内嵌 PlayerFragment、直播内嵌子槽位），不重复叠遮罩、不触发解除静音 */
        data object HomeDescendant : MatchResult
        /** 明确放行的非首页页面（动态、搜索、视频详情、私信、个人主页等），进入前台时立即解除静音 */
        data object Excluded : MatchResult
        /** 外壳容器或辅助组件（MainFragment / HomeFragmentV2 / Dialog / ReportFragment 等），不处理 */
        data object NonFeed : MatchResult
    }

    /** 首页多标签外壳容器关键字（其直接子 Fragment 即为各首页频道页） */
    val HOME_CONTAINER_KEYWORDS = listOf(
        "main2.homefragment",
        "homefragmentv2",
        "baseprimarymultipagefragment"
    )

    /** 禁止直接挂载遮罩的外壳与弹窗类关键字 */
    val CONTAINER_DENY_KEYWORDS = listOf(
        "main2.mainfragment",
        "main2.homefragment",
        "homefragmentv2",
        "baseprimarymultipagefragment",
        "basemainframefragment",
        "startupfragment",
        "reportfragment",
        "mediatorfragment",
        "exhibitionfragment",
        "dialog",
        "popup",
        "bottomsheet",
        "halfscreen",
        "drawer",
        "sidebar",
        "guide",
        "permission"
    )

    /** 首页内部常见的辅助内嵌 Fragment（绝不作为页面根挂载遮罩，也不得触发解除静音） */
    val HOME_INTERNAL_CHILD_KEYWORDS = listOf(
        "playerfragment",
        "livehomefragment",
        "livevideofeedfragment"
    )

    /** 实机确认的哔哩哔哩 v9.21.0 首页 6 大分区规则 */
    val HOME_SUBTAB_RULES: List<FeedRule> = listOf(
        FeedRule("pegasusfragment", "feed_recommend", "推荐"),
        FeedRule("livetabfragment", "feed_live", "直播"),
        FeedRule("indexhotfragment", "feed_hot", "热门"),
        FeedRule("bangumihomeflowfragment", "feed_bangumi", "动画/影视"),
        FeedRule("eventtopichomefragment", "feed_event", "活动页"),
        FeedRule("promo.index", "feed_recommend", "推荐")
    )

    /** 严格安全白名单（仅作用于非 HomeFragmentV2 路径，保护动态、搜索、视频播放、私信、收藏与个人主页） */
    val EXCLUDE_FRAGMENT_KEYWORDS = listOf(
        "followinghomefragment",
        "dynamichometab",
        "dynamic",
        "following",
        "search",
        "detail",
        "unitedbiz",
        "bangumidetail",
        "liveroom",
        "storyvideo",
        "story.",
        "mine",
        "space",
        "profile",
        "usercenter",
        "favorite",
        "collect",
        "history",
        "watchlater",
        "communication",
        "message",
        "whisper",
        "chat",
        "im.",
        "reply",
        "comment",
        "mall",
        "vipmall",
        "publish",
        "upper",
        "setting",
        "login",
        "webview",
        "browser",
        "player"
    )

    fun isHomeContainerName(className: String): Boolean {
        val lower = className.lowercase()
        return HOME_CONTAINER_KEYWORDS.any { lower.contains(it) }
    }

    fun isContainerDenied(className: String): Boolean {
        val lower = className.lowercase()
        return CONTAINER_DENY_KEYWORDS.any { lower.contains(it) }
    }

    fun isMainHostActivityName(className: String): Boolean {
        val lower = className.lowercase()
        return lower.endsWith(".mainactivityv2") ||
            lower.endsWith(".mainactivity") ||
            lower.contains("tv.danmaku.bili.mainactivity")
    }

    /**
     * 综合分类一个 Fragment：
     * 1. 外壳容器与弹窗永远返回 NonFeed；
     * 2. 若直接父级为 HomeFragmentV2：统一判定为首页子分区 Feed（优先于白名单，确保包名含 following 的 EventTopicHomeFragment 也被屏蔽）；
     *    特例：若自身是内嵌播放器/子槽位，归入 HomeDescendant；
     * 3. 若祖先链含 HomeFragmentV2（孙级子 Fragment，如 Pegasus 内嵌 PlayerFragment、LiveTab 内嵌 LiveHomeFragment）：返回 HomeDescendant，
     *    既避免重复叠遮罩，又防止内嵌 PlayerFragment 误触解除静音；
     * 4. 非首页容器下：优先检查首页已知叶子规则（应对未来改版父链变化），再匹配安全白名单返回 Excluded。
     */
    fun classify(
        fragmentClassName: String,
        isDirectChildOfHomeContainer: Boolean = false,
        hasHomeContainerAncestor: Boolean = false
    ): MatchResult {
        val lower = fragmentClassName.lowercase()

        if (isContainerDenied(lower)) {
            return MatchResult.NonFeed
        }

        if (isDirectChildOfHomeContainer) {
            if (HOME_INTERNAL_CHILD_KEYWORDS.any { lower.contains(it) }) {
                return MatchResult.HomeDescendant
            }
            val matched = HOME_SUBTAB_RULES.firstOrNull { lower.contains(it.keyword) }
            return if (matched != null) {
                MatchResult.Feed(matched.feedKey, matched.label)
            } else {
                MatchResult.Feed("feed_home_subtab", "首页频道")
            }
        }

        if (hasHomeContainerAncestor) {
            return MatchResult.HomeDescendant
        }

        // 兜底：若未来 B 站重命名 HomeFragmentV2 导致父链未命中，仍可按高置信叶子类名命中首页分区
        HOME_SUBTAB_RULES.firstOrNull { lower.contains(it.keyword) }?.let { rule ->
            if (!lower.contains("search") && !lower.contains("detail")) {
                return MatchResult.Feed(rule.feedKey, rule.label)
            }
        }

        if (EXCLUDE_FRAGMENT_KEYWORDS.any { lower.contains(it) }) {
            return MatchResult.Excluded
        }

        return MatchResult.NonFeed
    }
}
