package io.github.bilihomehider.core.logic

import io.github.bilihomehider.core.model.ModuleConfig

enum class BottomTabKind {
    HOME,
    DYNAMIC,
    PUBLISH,
    MALL,
    MINE,
    OTHER
}

enum class TabRowMatch {
    NONE,
    STRUCTURAL,
    CONFIRMED
}

/**
 * 纯 Kotlin 的哔哩哔哩底部导航栏入口分类器。
 *
 * 基于哔哩哔哩 v9.21.0 实机核验的 TabHost(@id/bottom_navigation) 结构：
 * - 5 项依次为：首页、关注/动态（tab_id="dynamic"）、+ 发布（HomeTabPublishView VISIBLE）、会员购、我的；
 * - 实机注意：每个 Tab 容器内部都存在 @id/home_publish_icon，但仅「+ 发布」项为 VISIBLE，其余 4 项为 GONE；
 * - 始终保护「首页」与「我的」不可隐藏。
 */
object BiliBottomBarMatcher {

    const val TAB_HOST_CLASS_KEYWORD = "lib.homepage.widget.tabhost"

    fun isBottomBarHost(className: String): Boolean {
        val lower = className.lowercase()
        return lower.contains(TAB_HOST_CLASS_KEYWORD) ||
            (lower.contains("homepage") && lower.endsWith(".tabhost"))
    }

    fun classifyTab(
        tabId: String?,
        contentDesc: String?,
        labelText: String?,
        hasVisiblePublishIcon: Boolean = false,
        tabUri: String? = null,
        isPublishModelFlag: Boolean = false
    ): BottomTabKind {
        if (hasVisiblePublishIcon || isPublishModelFlag) {
            return BottomTabKind.PUBLISH
        }

        val id = tabId?.trim()?.lowercase().orEmpty()
        if (id.isNotEmpty()) {
            when {
                id == "home" || id == "main" || id == "homepage" || id.contains("home_tab") ->
                    return BottomTabKind.HOME
                id == "mine" || id == "me" || id == "my" || id == "user" ->
                    return BottomTabKind.MINE
                id == "dynamic" || id == "following" || id == "follow" || id.contains("dynamic") ->
                    return BottomTabKind.DYNAMIC
                id == "publish" || id == "post" || id == "plus" || id == "create" || id.contains("publish") ->
                    return BottomTabKind.PUBLISH
                id == "mall" || id == "vip_mall" || id == "vip" || id == "shop" || id == "store" || id.contains("mall") ->
                    return BottomTabKind.MALL
            }
        }

        val uri = tabUri?.trim()?.lowercase().orEmpty()
        if (uri.isNotEmpty()) {
            when {
                uri.contains("/main/home") || uri.endsWith("://home") ->
                    return BottomTabKind.HOME
                uri.contains("/mine") || uri.contains("user_center/mine") || uri.contains("/space") ->
                    return BottomTabKind.MINE
                uri.contains("center_plus") || uri.contains("add_archive") || uri.contains("publish") || uri.contains("uper/") ->
                    return BottomTabKind.PUBLISH
                uri.contains("/mall") || uri.contains("vip_mall") || uri.contains("mall/") || uri.contains("show.bilibili") ->
                    return BottomTabKind.MALL
                uri.contains("/following") || uri.contains("/dynamic") || uri.contains("following_home") ->
                    return BottomTabKind.DYNAMIC
            }
        }

        val label = labelText?.trim()?.lowercase().orEmpty()
        val desc = contentDesc?.trim()?.lowercase().orEmpty()
        val combined = listOf(label, desc).filter { it.isNotEmpty() }.joinToString(" ")
        if (combined.isEmpty()) return BottomTabKind.OTHER

        return when {
            label == "首页" || label == "home" || desc == "首页" || desc == "home" ->
                BottomTabKind.HOME
            label == "我的" || label == "我" || label == "me" || label == "mine" || desc == "我的" || desc == "mine" ->
                BottomTabKind.MINE
            combined.contains("发布") || combined.contains("投稿") ||
                label == "publish" || label == "post" || label == "create" || desc.contains("publish") ->
                BottomTabKind.PUBLISH
            combined.contains("会员购") || combined.contains("商城") || combined.contains("购物") ||
                label == "mall" || label == "shop" || label == "store" || desc.contains("mall") ->
                BottomTabKind.MALL
            combined.contains("动态") || combined.contains("关注") ||
                label == "dynamic" || label == "following" || label == "moments" ||
                desc.contains("dynamic") || desc.contains("following") ->
                BottomTabKind.DYNAMIC
            else -> BottomTabKind.OTHER
        }
    }

    private val ASSET_URI_EXTENSIONS = listOf(".svga", ".png", ".webp", ".jpg", ".jpeg", ".gif", ".json", ".lottie")

    /**
     * 从多个候选字段中挑出真正的页面路由 URI，避免被平板 HD 版 TabHost$i.k/l 的 SVGA 动画资源 URL 误导。
     */
    fun selectRouteUri(candidates: Iterable<String?>): String? {
        val cleaned = candidates.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
        cleaned.firstOrNull { it.startsWith("bilibili://", ignoreCase = true) }?.let { return it }
        return cleaned.firstOrNull { cand ->
            if (!cand.contains("://")) return@firstOrNull false
            val lower = cand.lowercase()
            if (lower.startsWith("file://")) return@firstOrNull false
            val pathPart = lower.substringBefore('?').substringBefore('#')
            ASSET_URI_EXTENSIONS.none { pathPart.endsWith(it) }
        }
    }

    data class TabRowCandidateScore(
        val match: TabRowMatch,
        val distinctKnownTabCount: Int,
        val childCount: Int,
        val depth: Int,
        val matchesExpectedCount: Boolean = false
    )

    /**
     * 评估缺失 @id/container 时兜底命中的 LinearLayout 是否为真实底栏/侧栏 Tab 行容器：
     * - 仅接受 3..8 个直接子项（避免误匹配单个 Tab 内部常见的 2 子项 [ImageView, TextView] 容器）；
     * - 至少 2 个不同类型（distinct）的已知 Tab（首页 / 我的 / 动态等）时判定为 CONFIRMED，
     *   避免单个发布 Tab 内 [FrameLayout(publish_icon), TextView("发布"), Badge] 产生重复 PUBLISH 计数而误命中；
     * - 否则要求至少 2 个且过半直接子项为 ViewGroup（排除 [ImageView, TextView, Badge] 叶子布局）才作为 STRUCTURAL 兜底。
     */
    fun evaluateTabRowCandidate(
        childCount: Int,
        viewGroupChildCount: Int,
        distinctKnownTabCount: Int
    ): TabRowMatch {
        if (childCount !in 3..8) return TabRowMatch.NONE
        val distinct = distinctKnownTabCount.coerceIn(0, childCount)
        if (distinct >= 2) return TabRowMatch.CONFIRMED
        val groups = viewGroupChildCount.coerceIn(0, childCount)
        if (groups >= 2 && groups * 2 >= childCount) {
            return TabRowMatch.STRUCTURAL
        }
        return TabRowMatch.NONE
    }

    /**
     * 比较兜底遍历中两个候选 LinearLayout 的优劣，防止外层包装容器压过内层真实 Tab 行：
     * 1. CONFIRMED 永远优于 STRUCTURAL；
     * 2. 匹配 TabHost#getTabs() 期望项数者优先；
     * 3. distinct 已知 Tab 类型数越多越优；
     * 4. CONFIRMED 平局时更深层级优先，其次子项数更多；STRUCTURAL 平局时子项数更多优先，其次更深层级。
     */
    fun isBetterTabRowCandidate(
        candidate: TabRowCandidateScore,
        currentBest: TabRowCandidateScore?
    ): Boolean {
        if (candidate.match == TabRowMatch.NONE) return false
        if (currentBest == null || currentBest.match == TabRowMatch.NONE) return true
        if (candidate.match != currentBest.match) {
            return candidate.match == TabRowMatch.CONFIRMED
        }
        if (candidate.matchesExpectedCount != currentBest.matchesExpectedCount) {
            return candidate.matchesExpectedCount
        }
        if (candidate.distinctKnownTabCount != currentBest.distinctKnownTabCount) {
            return candidate.distinctKnownTabCount > currentBest.distinctKnownTabCount
        }
        return if (candidate.match == TabRowMatch.CONFIRMED) {
            if (candidate.depth != currentBest.depth) candidate.depth > currentBest.depth
            else candidate.childCount > currentBest.childCount
        } else {
            if (candidate.childCount != currentBest.childCount) candidate.childCount > currentBest.childCount
            else candidate.depth > currentBest.depth
        }
    }

    fun shouldHideTab(kind: BottomTabKind, config: ModuleConfig): Boolean {
        if (!config.masterEnabled) return false
        return when (kind) {
            BottomTabKind.MALL -> config.hideMallTab
            BottomTabKind.PUBLISH -> config.hidePublishButton
            BottomTabKind.DYNAMIC -> config.hideDynamicTab
            BottomTabKind.HOME, BottomTabKind.MINE, BottomTabKind.OTHER -> false
        }
    }
}
