package io.github.bilihomehider.core.logic

import io.github.bilihomehider.core.model.ModuleConfig

/**
 * 纯 Kotlin 的哔哩哔哩搜索栏联想词屏蔽策略（可直接在 JVM 单元测试）。
 *
 * 屏蔽顶部搜索框（@id/expand_search -> SwitchTextView @id/search_text）以及主搜索页输入框
 * （BiliMainSearchActivity -> OgvSearchView#setQueryHint）中的热搜与 UP 主更新联想词，
 * 替换为极简中性占位词，100% 保留主动输入搜索与搜索结果页。
 */
object BiliSearchHintPolicy {

    data class SearchWidgetUpdate(
        val newText: String? = null,
        val newHint: String? = null,
        val clearAnimation: Boolean = false,
        val capturedOriginalText: String? = null,
        val capturedOriginalHint: String? = null,
        val textMaskedByModule: Boolean = false,
        val hintMaskedByModule: Boolean = false
    )

    fun shouldHideSearchHint(config: ModuleConfig): Boolean =
        config.masterEnabled && config.hideSearchHint

    fun isNeutralPlaceholder(text: CharSequence?): Boolean {
        val trimmed = text?.toString()?.trim().orEmpty()
        return trimmed.isEmpty() ||
            trimmed == "搜索" ||
            trimmed.equals("Search", ignoreCase = true)
    }

    fun isHomeSearchTextWidget(className: String?, idEntryName: String? = null): Boolean {
        if (idEntryName == "search_text" || idEntryName == "expand_search") return true
        val cn = className ?: return false
        return cn.endsWith(".SwitchTextView") || cn.endsWith(".TintSwitchTextView")
    }

    fun isMainSearchHintTarget(viewClassName: String?, activityClassName: String?): Boolean {
        val vcn = viewClassName.orEmpty()
        val acn = activityClassName.orEmpty()
        return vcn.endsWith(".OgvSearchView") ||
            acn.endsWith(".BiliMainSearchActivity") ||
            acn.contains("search2.BiliMainSearch", ignoreCase = true) ||
            acn.contains("search.main.BiliMainSearch", ignoreCase = true)
    }

    /**
     * 统一规划首页搜索栏 TextView 的遮蔽与还原动作：
     * - 兼容手机版轮播 SwitchTextView（文案在 text，需清动画）与平板 HD 版 hint-only TintTextView（text 为空、文案在 hint）；
     * - 当 text 为空且为 hint-only 控件时，绝不往空 text 写入占位词，确保关闭开关后可无损还原原始 hint；
     * - 显式追踪 textMaskedByModule / hintMaskedByModule：仅还原确实由本模块遮蔽过的字段，绝不在关闭开关时把历史文案写回宿主。
     */
    fun planWidgetUpdate(
        currentText: CharSequence?,
        currentHint: CharSequence?,
        savedOriginalText: String?,
        savedOriginalHint: String?,
        shouldHide: Boolean,
        placeholder: String,
        isAnimated: Boolean,
        wasTextMaskedByModule: Boolean = false,
        wasHintMaskedByModule: Boolean = false
    ): SearchWidgetUpdate {
        val text = currentText?.toString().orEmpty()
        val hint = currentHint?.toString().orEmpty()
        val capturedText = text.takeIf { !isNeutralPlaceholder(it) }
        val capturedHint = hint.takeIf { !isNeutralPlaceholder(it) }
        val effectiveOrigText = capturedText ?: savedOriginalText
        val effectiveOrigHint = capturedHint ?: savedOriginalHint

        val currentlyTextMasked = wasTextMaskedByModule && capturedText == null && text.isNotEmpty()
        val currentlyHintMasked = wasHintMaskedByModule && capturedHint == null && hint.isNotEmpty()

        if (shouldHide) {
            return if (text.isEmpty() && (hint.isNotEmpty() || !effectiveOrigHint.isNullOrEmpty())) {
                val replaceHint = placeholder.takeIf { hint != it }
                SearchWidgetUpdate(
                    newHint = replaceHint,
                    capturedOriginalText = capturedText,
                    capturedOriginalHint = capturedHint,
                    textMaskedByModule = false,
                    hintMaskedByModule = currentlyHintMasked || replaceHint != null
                )
            } else if (text.isEmpty() && hint.isEmpty() && !isAnimated) {
                SearchWidgetUpdate(
                    capturedOriginalText = capturedText,
                    capturedOriginalHint = capturedHint,
                    textMaskedByModule = false,
                    hintMaskedByModule = false
                )
            } else {
                val replaceText = placeholder.takeIf { text != it }
                val replaceHint = placeholder.takeIf {
                    hint.isNotEmpty() && (!isNeutralPlaceholder(hint) || currentlyHintMasked) && hint != it
                }
                SearchWidgetUpdate(
                    newText = replaceText,
                    newHint = replaceHint,
                    clearAnimation = isAnimated && replaceText != null,
                    capturedOriginalText = capturedText,
                    capturedOriginalHint = capturedHint,
                    textMaskedByModule = currentlyTextMasked || replaceText != null,
                    hintMaskedByModule = currentlyHintMasked || replaceHint != null
                )
            }
        }

        val restoreText = effectiveOrigText?.takeIf {
            currentlyTextMasked && it.isNotEmpty() && isNeutralPlaceholder(text) && text != it
        }
        val restoreHint = effectiveOrigHint?.takeIf {
            currentlyHintMasked && it.isNotEmpty() && isNeutralPlaceholder(hint) && hint != it
        }
        return SearchWidgetUpdate(
            newText = restoreText,
            newHint = restoreHint,
            clearAnimation = false,
            capturedOriginalText = capturedText,
            capturedOriginalHint = capturedHint,
            textMaskedByModule = false,
            hintMaskedByModule = false
        )
    }
}
