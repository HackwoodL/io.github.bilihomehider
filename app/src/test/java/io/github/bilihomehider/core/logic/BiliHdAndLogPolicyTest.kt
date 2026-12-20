package io.github.bilihomehider.core.logic

import android.content.SharedPreferences
import io.github.bilihomehider.LogEmitDecision
import io.github.bilihomehider.LogPolicyGate
import io.github.bilihomehider.core.model.AppLanguage
import io.github.bilihomehider.core.model.FloatingPillMode
import io.github.bilihomehider.core.model.LogMode
import io.github.bilihomehider.core.model.ModuleConfig
import io.github.bilihomehider.hook.BridgeFailureLogAction
import io.github.bilihomehider.hook.BridgeFallbackState
import io.github.bilihomehider.ipc.BridgeContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliHdAndLogPolicyTest {

    @Test
    fun supportedTargetCoversMobileAndHdMainProcessesOnly() {
        assertTrue(ModuleConfig.isSupportedTarget("tv.danmaku.bili", "tv.danmaku.bili"))
        assertTrue(ModuleConfig.isSupportedTarget("tv.danmaku.bilibilihd", "tv.danmaku.bilibilihd"))
        assertFalse(ModuleConfig.isSupportedTarget("tv.danmaku.bili", "tv.danmaku.bili:ijkservice"))
        assertFalse(ModuleConfig.isSupportedTarget("tv.danmaku.bilibilihd", "tv.danmaku.bilibilihd:ijkservice"))
        assertFalse(ModuleConfig.isSupportedTarget("tv.danmaku.bilibilihd", "tv.danmaku.bilibilihd:pushservice"))
        assertFalse(ModuleConfig.isSupportedTarget("com.bilibili.app.in", "com.bilibili.app.in"))
        assertFalse(ModuleConfig.isSupportedTarget(null, null))
    }

    @Test
    fun feedMatcherSupportsBilibiliHdSubtabsAndExclusionsWhilePreservingMobileBehavior() {
        // On Bilibili HD v2.0.1, LiveHomeFragment is a DIRECT child of HomeFragmentV2 (no LiveTabFragment wrapper)
        assertEquals(
            BiliFeedMatcher.MatchResult.Feed("feed_live", "直播"),
            BiliFeedMatcher.classify(
                "com.bilibili.bililive.videoliveplayer.ui.live.home.LiveHomeFragment",
                isDirectChildOfHomeContainer = true,
                hasHomeContainerAncestor = true
            )
        )
        // On mobile v9.21.0, LiveHomeFragment is a GRANDCHILD (under LiveTabFragment) -> still HomeDescendant!
        assertEquals(
            BiliFeedMatcher.MatchResult.HomeDescendant,
            BiliFeedMatcher.classify(
                "com.bilibili.bililive.biz.livehome.indexfeed.ui.live.home.LiveHomeFragment",
                isDirectChildOfHomeContainer = false,
                hasHomeContainerAncestor = true
            )
        )
        // HD OGV/Bangumi tab under HomeFragmentV2 -> shielded; standalone outside HomeFragmentV2 -> NOT falsely shielded
        assertEquals(
            BiliFeedMatcher.MatchResult.Feed("feed_bangumi", "动画/影视"),
            BiliFeedMatcher.classify(
                "com.bilibili.ogv.operation.entrance.standalone.BangumiOperationTabFragment",
                isDirectChildOfHomeContainer = true
            )
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.NonFeed,
            BiliFeedMatcher.classify(
                "com.bilibili.ogv.operation.entrance.standalone.BangumiOperationTabFragment",
                isDirectChildOfHomeContainer = false,
                hasHomeContainerAncestor = false
            )
        )
        // HD safe non-home fragments must be Excluded
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("tv.danmaku.bilibilihd.ui.main.mine.HdMineFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("tv.danmaku.bilibilihd.ui.main.mine.HdHomeUserCenterFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("tv.danmaku.bilibilihd.ui.main.mine.HdWatchLaterFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("tv.danmaku.bilibilihd.ui.main.playset.HdPlaySetFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("tv.danmaku.bili.ui.offline.HdOfflineHomeFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("com.bilibili.search.discover.BiliMainSearchDiscoverFragment")
        )
        assertEquals(
            BiliFeedMatcher.MatchResult.Excluded,
            BiliFeedMatcher.classify("com.bilibili.pegasus.channelv2.home.compose.CategoryHdFragment")
        )
    }

    @Test
    fun bottomBarRouteUriSelectionIgnoresHdSvgaAssetUrls() {
        // In Bilibili HD v2.0.1, TabHost$i.k holds SVGA animation URL/file URI while .j holds the actual route URI
        assertEquals(
            "bilibili://main/home",
            BiliBottomBarMatcher.selectRouteUri(
                listOf("file:///data/user/0/tv.danmaku.bilibilihd/files/tab_home.svga", "bilibili://main/home")
            )
        )
        assertEquals(
            "bilibili://mall/home",
            BiliBottomBarMatcher.selectRouteUri(
                listOf("https://i0.hdslb.com/bfs/tab_mall.svga?v=1", "bilibili://mall/home")
            )
        )
        // Web route fallback (e.g. show.bilibili.com) still works when no bilibili:// URI exists
        assertEquals(
            "https://show.bilibili.com/platform/home.html",
            BiliBottomBarMatcher.selectRouteUri(
                listOf("https://i0.hdslb.com/bfs/icon.png", "https://show.bilibili.com/platform/home.html")
            )
        )
        // Only asset/non-URI strings -> null so classifyTab falls back to tabId/label
        assertEquals(
            null,
            BiliBottomBarMatcher.selectRouteUri(
                listOf("file:///tmp/anim.svga", "https://i0.hdslb.com/bfs/badge.webp", "plain_text")
            )
        )
    }

    @Test
    fun searchHintPolicyCoversBilibiliHdWidgetsAndSearchActivity() {
        assertTrue(BiliSearchHintPolicy.isHomeSearchTextWidget("com.bilibili.magicasakura.widgets.TintTextView", "expand_search"))
        assertTrue(BiliSearchHintPolicy.isHomeSearchTextWidget("com.bilibili.pegasus.widgets.TintSwitchTextView", null))
        assertTrue(
            BiliSearchHintPolicy.isMainSearchHintTarget(
                "com.bilibili.search.ogv.OgvSearchView",
                "com.bilibili.search.main.BiliMainSearchActivity"
            )
        )
        assertTrue(
            BiliSearchHintPolicy.isMainSearchHintTarget(
                "tv.danmaku.bili.widget.SearchView",
                "com.bilibili.search.main.BiliMainSearchActivity"
            )
        )
    }

    @Test
    fun mainHostActivityMatcherCoversMobileAndHdVariantsAndRejectsFakes() {
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bili.MainActivityV2"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bili.MainActivity"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.MainActivity"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.MainActivityV2"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.MainActivityV3"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.main.MainActivityV3"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.HdMainActivity"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.main.HdMainActivityV2"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.main.HdMainActivityV3"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.PadMainActivity"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.main.PadMainActivityV2"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.main.PadMainActivityV3"))
        assertTrue(BiliFeedMatcher.isMainHostActivityName("com.bilibili.app.MainActivityV2"))

        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bili.MainActivitySplash"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.MainActivityDialog"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.MainActivityV2\$SubDialog"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("com.thirdparty.sdk.MainActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("MainActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bili.fakepage.FakeMainActivityV2"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.fakepage.FakeHdMainActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.fakepage.FakePadMainActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("com.bilibili.search.main.BiliMainSearchActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName("tv.danmaku.bilibilihd.ui.detail.VideoDetailsActivity"))
        assertFalse(BiliFeedMatcher.isMainHostActivityName(""))
    }

    @Test
    fun searchWidgetUpdatePlanPreservesHintOnlyWidgetsAndRestoresCleanly() {
        // 1. HD hint-only TintTextView (@id/expand_search): empty text, hotword in hint
        val firstMask = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "热搜推荐词",
            savedOriginalText = null,
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = false
        )
        assertNull(firstMask.newText)
        assertEquals("搜索", firstMask.newHint)
        assertFalse(firstMask.clearAnimation)
        assertNull(firstMask.capturedOriginalText)
        assertEquals("热搜推荐词", firstMask.capturedOriginalHint)
        assertFalse(firstMask.textMaskedByModule)
        assertTrue(firstMask.hintMaskedByModule)

        // 2. Subsequent TextWatcher onTextChanged with empty incoming text must NOT overwrite empty tv.text
        val emptyTextChanged = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "搜索",
            savedOriginalText = null,
            savedOriginalHint = "热搜推荐词",
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = false,
            wasTextMaskedByModule = firstMask.textMaskedByModule,
            wasHintMaskedByModule = firstMask.hintMaskedByModule
        )
        assertNull(emptyTextChanged.newText)
        assertNull(emptyTextChanged.newHint)
        assertFalse(emptyTextChanged.clearAnimation)
        assertFalse(emptyTextChanged.textMaskedByModule)
        assertTrue(emptyTextChanged.hintMaskedByModule)

        // 3. Empty incoming text while a fresh hotword appeared in hint -> capture & mask hint only
        val freshHintOnEmptyText = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "新热搜词",
            savedOriginalText = null,
            savedOriginalHint = "热搜推荐词",
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = false,
            wasTextMaskedByModule = emptyTextChanged.textMaskedByModule,
            wasHintMaskedByModule = emptyTextChanged.hintMaskedByModule
        )
        assertNull(freshHintOnEmptyText.newText)
        assertEquals("搜索", freshHintOnEmptyText.newHint)
        assertFalse(freshHintOnEmptyText.clearAnimation)
        assertEquals("新热搜词", freshHintOnEmptyText.capturedOriginalHint)
        assertFalse(freshHintOnEmptyText.textMaskedByModule)
        assertTrue(freshHintOnEmptyText.hintMaskedByModule)

        // 4. Language change (ZH -> EN) updates masked hint without touching empty text
        val langSwitchHint = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "搜索",
            savedOriginalText = null,
            savedOriginalHint = "新热搜词",
            shouldHide = true,
            placeholder = "Search",
            isAnimated = false,
            wasTextMaskedByModule = freshHintOnEmptyText.textMaskedByModule,
            wasHintMaskedByModule = freshHintOnEmptyText.hintMaskedByModule
        )
        assertNull(langSwitchHint.newText)
        assertEquals("Search", langSwitchHint.newHint)
        assertFalse(langSwitchHint.clearAnimation)
        assertFalse(langSwitchHint.textMaskedByModule)
        assertTrue(langSwitchHint.hintMaskedByModule)

        // 5. Toggling hideSearchHint OFF restores original hint cleanly while keeping tv.text empty
        //    (even if a stale savedOriginalText existed from an earlier text-mode state!)
        val restoreHintOnly = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "Search",
            savedOriginalText = "旧正文热搜",
            savedOriginalHint = "新热搜词",
            shouldHide = false,
            placeholder = "Search",
            isAnimated = false,
            wasTextMaskedByModule = langSwitchHint.textMaskedByModule,
            wasHintMaskedByModule = langSwitchHint.hintMaskedByModule
        )
        assertNull(restoreHintOnly.newText)
        assertEquals("新热搜词", restoreHintOnly.newHint)
        assertFalse(restoreHintOnly.clearAnimation)
        assertFalse(restoreHintOnly.textMaskedByModule)
        assertFalse(restoreHintOnly.hintMaskedByModule)

        // 5b. Once restored (not masked), if host later clears text/hint while hideSearchHint=false -> MUST be no-op
        val afterRestoreHostCleared = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "搜索",
            savedOriginalText = "旧正文热搜",
            savedOriginalHint = "新热搜词",
            shouldHide = false,
            placeholder = "搜索",
            isAnimated = false,
            wasTextMaskedByModule = restoreHintOnly.textMaskedByModule,
            wasHintMaskedByModule = restoreHintOnly.hintMaskedByModule
        )
        assertNull(afterRestoreHostCleared.newText)
        assertNull(afterRestoreHostCleared.newHint)
        assertFalse(afterRestoreHostCleared.textMaskedByModule)
        assertFalse(afterRestoreHostCleared.hintMaskedByModule)

        // 5c. When hideSearchHint/masterEnabled was OFF and module NEVER masked tv.text, host setting "" or "搜索" stays untouched
        val disabledNeverMasked = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "搜索",
            currentHint = "",
            savedOriginalText = "历史热搜词",
            savedOriginalHint = null,
            shouldHide = false,
            placeholder = "搜索",
            isAnimated = true,
            wasTextMaskedByModule = false,
            wasHintMaskedByModule = false
        )
        assertNull(disabledNeverMasked.newText)
        assertNull(disabledNeverMasked.newHint)

        // 6. Uninitialized non-animated widget (empty text + empty hint) must not be polluted with text
        val uninitNonAnim = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "",
            savedOriginalText = null,
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = false
        )
        assertNull(uninitNonAnim.newText)
        assertNull(uninitNonAnim.newHint)
        assertFalse(uninitNonAnim.clearAnimation)
        assertFalse(uninitNonAnim.textMaskedByModule)
        assertFalse(uninitNonAnim.hintMaskedByModule)

        // 7. Non-animated widget with hotword in text masks text WITHOUT clearing animation
        val nonAnimText = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "热搜正文",
            currentHint = "",
            savedOriginalText = null,
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = false
        )
        assertEquals("搜索", nonAnimText.newText)
        assertNull(nonAnimText.newHint)
        assertFalse(nonAnimText.clearAnimation)
        assertEquals("热搜正文", nonAnimText.capturedOriginalText)
        assertTrue(nonAnimText.textMaskedByModule)

        // 8. Animated SwitchTextView clears animation when replacing text and restores cleanly when toggled off
        val animHotword = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "花落桑u 19小时前更新",
            currentHint = "",
            savedOriginalText = null,
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = true
        )
        assertEquals("搜索", animHotword.newText)
        assertTrue(animHotword.clearAnimation)
        assertEquals("花落桑u 19小时前更新", animHotword.capturedOriginalText)
        assertTrue(animHotword.textMaskedByModule)

        val animEmpty = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "",
            currentHint = "",
            savedOriginalText = null,
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = true
        )
        assertEquals("搜索", animEmpty.newText)
        assertTrue(animEmpty.clearAnimation)
        assertTrue(animEmpty.textMaskedByModule)

        val animAlreadyMasked = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "搜索",
            currentHint = "",
            savedOriginalText = "花落桑u 19小时前更新",
            savedOriginalHint = null,
            shouldHide = true,
            placeholder = "搜索",
            isAnimated = true,
            wasTextMaskedByModule = animHotword.textMaskedByModule,
            wasHintMaskedByModule = animHotword.hintMaskedByModule
        )
        assertNull(animAlreadyMasked.newText)
        assertFalse(animAlreadyMasked.clearAnimation)
        assertTrue(animAlreadyMasked.textMaskedByModule)

        val animRestore = BiliSearchHintPolicy.planWidgetUpdate(
            currentText = "搜索",
            currentHint = "",
            savedOriginalText = "花落桑u 19小时前更新",
            savedOriginalHint = null,
            shouldHide = false,
            placeholder = "搜索",
            isAnimated = true,
            wasTextMaskedByModule = animAlreadyMasked.textMaskedByModule,
            wasHintMaskedByModule = animAlreadyMasked.hintMaskedByModule
        )
        assertEquals("花落桑u 19小时前更新", animRestore.newText)
        assertFalse(animRestore.clearAnimation)
        assertFalse(animRestore.textMaskedByModule)
    }

    @Test
    fun tabRowCandidateHeuristicRejectsInnerIconLabelContainersAndMatchesRealRows() {
        // 2-child inner [ImageView, TextView] inside a tab item must NEVER match
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(2, 0, 1))
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(2, 2, 2))
        // 3-child inner [ImageView, TextView("首页"), Badge] or [FrameLayout(publish_icon), TextView("发布"), Badge]
        // (even if two children match PUBLISH, distinctKnownTabCount is 1!) -> NONE
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(3, 0, 1))
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(3, 1, 1))
        // Out of range child counts -> NONE
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(0, 0, 0))
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(1, 1, 1))
        assertEquals(TabRowMatch.NONE, BiliBottomBarMatcher.evaluateTabRowCandidate(9, 9, 5))

        // Real 5-tab bottom bar / 4-tab HD vertical rail -> CONFIRMED
        assertEquals(TabRowMatch.CONFIRMED, BiliBottomBarMatcher.evaluateTabRowCandidate(5, 5, 5))
        assertEquals(TabRowMatch.CONFIRMED, BiliBottomBarMatcher.evaluateTabRowCandidate(4, 4, 3))
        // 3-tab compound-drawable TextView row with recognized distinct labels -> CONFIRMED
        assertEquals(TabRowMatch.CONFIRMED, BiliBottomBarMatcher.evaluateTabRowCandidate(3, 0, 3))

        // Structural fallback when labels are not yet recognized (e.g. localized/custom tabs) -> STRUCTURAL
        assertEquals(TabRowMatch.STRUCTURAL, BiliBottomBarMatcher.evaluateTabRowCandidate(4, 4, 0))
        assertEquals(TabRowMatch.STRUCTURAL, BiliBottomBarMatcher.evaluateTabRowCandidate(5, 4, 1))
        assertEquals(TabRowMatch.STRUCTURAL, BiliBottomBarMatcher.evaluateTabRowCandidate(3, 2, 0))

        // Ranking: inner real tab row (4 distinct tabs, depth 1) beats outer wrapper (2 distinct tabs, depth 0)
        val outerWrapperConfirmed = BiliBottomBarMatcher.TabRowCandidateScore(
            match = TabRowMatch.CONFIRMED,
            distinctKnownTabCount = 2,
            childCount = 3,
            depth = 0
        )
        val innerRealRowConfirmed = BiliBottomBarMatcher.TabRowCandidateScore(
            match = TabRowMatch.CONFIRMED,
            distinctKnownTabCount = 4,
            childCount = 4,
            depth = 1
        )
        assertTrue(BiliBottomBarMatcher.isBetterTabRowCandidate(innerRealRowConfirmed, outerWrapperConfirmed))
        assertFalse(BiliBottomBarMatcher.isBetterTabRowCandidate(outerWrapperConfirmed, innerRealRowConfirmed))

        // Ranking: tie in distinctKnownTabCount -> deeper inner row beats outer wrapper
        val innerSameDistinct = outerWrapperConfirmed.copy(depth = 1)
        assertTrue(BiliBottomBarMatcher.isBetterTabRowCandidate(innerSameDistinct, outerWrapperConfirmed))

        // Ranking: CONFIRMED always beats STRUCTURAL even if STRUCTURAL is deeper or larger
        val structuralDeep = BiliBottomBarMatcher.TabRowCandidateScore(
            match = TabRowMatch.STRUCTURAL,
            distinctKnownTabCount = 0,
            childCount = 5,
            depth = 3,
            matchesExpectedCount = true
        )
        assertTrue(BiliBottomBarMatcher.isBetterTabRowCandidate(outerWrapperConfirmed, structuralDeep))
        assertFalse(BiliBottomBarMatcher.isBetterTabRowCandidate(structuralDeep, outerWrapperConfirmed))

        // Ranking: STRUCTURAL outer [Header, TabRow(5), Footer] (count 3, depth 0) loses to inner TabRow(5) (count 5, depth 1),
        // and TabRow(5) also beats a hypothetical inner 3-ViewGroup tab-item box (count 3, depth 2)
        val outerStructural = BiliBottomBarMatcher.TabRowCandidateScore(TabRowMatch.STRUCTURAL, 0, 3, depth = 0)
        val inner5TabStructural = BiliBottomBarMatcher.TabRowCandidateScore(TabRowMatch.STRUCTURAL, 0, 5, depth = 1)
        val nested3BoxStructural = BiliBottomBarMatcher.TabRowCandidateScore(TabRowMatch.STRUCTURAL, 0, 3, depth = 2)
        assertTrue(BiliBottomBarMatcher.isBetterTabRowCandidate(inner5TabStructural, outerStructural))
        assertFalse(BiliBottomBarMatcher.isBetterTabRowCandidate(nested3BoxStructural, inner5TabStructural))

        // Ranking: matching getTabs() expected count breaks ties in favor of the true tab row
        val matchingExpected = BiliBottomBarMatcher.TabRowCandidateScore(
            match = TabRowMatch.STRUCTURAL,
            distinctKnownTabCount = 0,
            childCount = 4,
            depth = 1,
            matchesExpectedCount = true
        )
        assertTrue(BiliBottomBarMatcher.isBetterTabRowCandidate(matchingExpected, inner5TabStructural))
    }

    @Test
    fun bridgeFallbackStateResetsXspWorkingAndEmitsTier2ConfigErrorOnce() {
        val state = BridgeFallbackState(longArrayOf(60_000L, 300_000L, 900_000L))
        assertFalse(state.xspWorking)
        assertFalse(state.isInBackoff(0L))

        // Tier 1 XSharedPreferences succeeds initially
        assertFalse(state.onXspReadResult(true))
        assertTrue(state.xspWorking)

        // Background telemetry fails while XSP works -> soft XSP log once, enters 60s backoff
        assertEquals(BridgeFailureLogAction.LOG_XSP_SOFT, state.recordBridgeFailure(0L, isConfigFallback = false))
        assertTrue(state.isInBackoff(0L))
        assertTrue(state.isInBackoff(59_999L))
        assertEquals(BridgeFailureLogAction.SUPPRESS, state.recordBridgeFailure(1_000L, isConfigFallback = false))

        // Tier 1 later returns null -> xspWorking resets to false, clears stale telemetry backoff for immediate Tier 2 probe
        assertTrue(state.onXspReadResult(false))
        assertFalse(state.xspWorking)
        assertFalse(state.isInBackoff(5_000L))

        // Subsequent Tier 1 null does NOT keep re-clearing backoff
        assertFalse(state.onXspReadResult(false))

        // Tier 2 config fallback fails -> MUST emit LOG_CONFIG_ERROR (not LOG_XSP_SOFT!), re-enters 60s backoff
        assertEquals(BridgeFailureLogAction.LOG_CONFIG_ERROR, state.recordBridgeFailure(5_000L, isConfigFallback = true))
        assertTrue(state.isInBackoff(64_999L))
        assertFalse(state.isInBackoff(65_000L))

        // Repeated Tier 2 config failures suppress log spam and escalate backoff (60s -> 300s -> 900s)
        assertEquals(BridgeFailureLogAction.SUPPRESS, state.recordBridgeFailure(65_000L, isConfigFallback = true))
        assertTrue(state.isInBackoff(364_999L))
        assertFalse(state.isInBackoff(365_000L))

        assertEquals(BridgeFailureLogAction.SUPPRESS, state.recordBridgeFailure(365_000L, isConfigFallback = true))
        assertTrue(state.isInBackoff(1_264_999L))
        assertFalse(state.isInBackoff(1_265_000L))

        // Background failure while xspWorking=false emits LOG_BACKGROUND_SOFT once
        assertEquals(BridgeFailureLogAction.LOG_BACKGROUND_SOFT, state.recordBridgeFailure(1_265_000L, isConfigFallback = false))
        assertEquals(BridgeFailureLogAction.SUPPRESS, state.recordBridgeFailure(1_266_000L, isConfigFallback = false))

        // BridgeProvider recovers -> clears backoff and log-once gates
        state.clearBridgeFailure()
        assertFalse(state.isInBackoff(1_266_000L))
        assertEquals(BridgeFailureLogAction.LOG_CONFIG_ERROR, state.recordBridgeFailure(1_267_000L, isConfigFallback = true))
    }

    @Test
    fun logPolicyGateAndPrefsRoundTripWorkCorrectly() {
        val gate = LogPolicyGate(LogMode.ERRORS_ONLY, 200, errorsOnlyHardCap = 2)
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('I'))
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('D'))
        assertEquals(LogEmitDecision.EMIT, gate.acquireSlot('E'))
        assertEquals(LogEmitDecision.EMIT, gate.acquireSlot('E'))
        assertEquals(LogEmitDecision.EMIT_TRUNCATION_NOTICE, gate.acquireSlot('E'))
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('E'))

        gate.configure(LogMode.OFF, 200)
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('E'))

        gate.configure(LogMode.VERBOSE, 2)
        assertTrue(gate.isVerboseAvailable())
        assertEquals(LogEmitDecision.EMIT, gate.acquireSlot('I'))
        assertEquals(LogEmitDecision.EMIT, gate.acquireSlot('D'))
        assertFalse(gate.isVerboseAvailable())
        assertEquals(LogEmitDecision.EMIT_TRUNCATION_NOTICE, gate.acquireSlot('I'))
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('I'))

        // Same config does not reset counter or bump generation
        val genBefore = gate.generation()
        gate.configure(LogMode.VERBOSE, 2)
        assertEquals(genBefore, gate.generation())
        assertEquals(LogEmitDecision.DROP, gate.acquireSlot('I'))

        // Unlimited verbose bumps generation
        gate.configure(LogMode.VERBOSE, 0)
        assertEquals(genBefore + 1, gate.generation())
        assertTrue(gate.isVerboseAvailable())
        repeat(100) {
            assertEquals(LogEmitDecision.EMIT, gate.acquireSlot('D'))
        }

        // Prefs round-trip + legacy diagnostic migration
        val prefs = InMemorySharedPreferences()
        val original = ModuleConfig(
            masterEnabled = false,
            mutePlayer = false,
            hideSearchHint = false,
            adaptiveOverlayTheme = false,
            hideMallTab = true,
            hidePublishButton = true,
            hideDynamicTab = true,
            showHint = true,
            customQuote = "Focus HD",
            showQuotaOnOverlay = false,
            timerEnabled = true,
            defaultSessionMinutes = 5,
            maxSessionMinutes = 40,
            cooldownMinutes = 10,
            remindEnabled = false,
            floatingPillMode = FloatingPillMode.ALWAYS,
            dailyLimitEnabled = true,
            dailyMaxMinutes = 60,
            dailyMaxSessions = 4,
            dayResetHour = 3,
            curfewEnabled = true,
            curfewStartMinute = 22 * 60,
            curfewEndMinute = 6 * 60,
            language = AppLanguage.EN,
            logMode = LogMode.VERBOSE,
            logMaxEntries = 500,
            forceLockRequestedAtMs = 1_700_000_000_000L,
            configVersion = 18L
        )
        BridgeContract.writeConfigToEditor(prefs.edit(), original).commit()
        assertEquals(original, BridgeContract.prefsToConfig(prefs))

        val legacy = InMemorySharedPreferences()
        legacy.edit().putBoolean(BridgeContract.KEY_DIAGNOSTIC, true).commit()
        assertEquals(LogMode.VERBOSE, BridgeContract.prefsToConfig(legacy).logMode)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { staged[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { staged[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { staged[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { staged[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { staged[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { staged[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { staged[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in staged) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
