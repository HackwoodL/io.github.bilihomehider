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
