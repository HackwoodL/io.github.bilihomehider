package io.github.bilihomehider.hook

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import de.robv.android.xposed.XSharedPreferences
import io.github.bilihomehider.BuildConfig
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.i18n.AppStrings
import io.github.bilihomehider.core.logic.DisciplineEngine
import io.github.bilihomehider.core.model.AppLanguage
import io.github.bilihomehider.core.model.DailyUsageRecord
import io.github.bilihomehider.core.model.ModuleConfig
import io.github.bilihomehider.core.model.TimerSnapshot
import io.github.bilihomehider.ipc.BridgeContract
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal enum class BridgeFailureLogAction {
    LOG_XSP_SOFT,
    LOG_BACKGROUND_SOFT,
    LOG_CONFIG_ERROR,
    SUPPRESS
}

/**
 * 纯 Kotlin 的 Tier 1 (XSharedPreferences) / Tier 2 (BridgeProvider) 容错与退避状态机，
 * 线程安全且不依赖 Android/Xposed 运行时，便于完整 JVM 单元测试。
 */
internal class BridgeFallbackState(
    private val backoffScheduleMs: LongArray = longArrayOf(60_000L, 300_000L, 900_000L)
) {
    @Volatile var xspWorking: Boolean = false
        private set
    private var lastFailureMono: Long = -1L
    private var failureCount: Int = 0
    private var configErrorLogged: Boolean = false
    private var softErrorLogged: Boolean = false

    /**
     * 更新 Tier 1 XSharedPreferences 读取结果。
     * @return true 表示 Tier 1 刚从可用跌落为不可用，调用方应立即尝试一次 Tier 2 降级而不受先前后台上报退避阻塞。
     */
    @Synchronized
    fun onXspReadResult(succeeded: Boolean): Boolean {
        val justFailed = xspWorking && !succeeded
        xspWorking = succeeded
        if (justFailed) {
            lastFailureMono = -1L
            failureCount = 0
            softErrorLogged = false
        }
        return justFailed
    }

    @Synchronized
    fun isInBackoff(nowMono: Long): Boolean {
        if (lastFailureMono < 0L || failureCount <= 0) return false
        val idx = (failureCount - 1).coerceIn(0, backoffScheduleMs.lastIndex)
        return (nowMono - lastFailureMono) < backoffScheduleMs[idx]
    }

    @Synchronized
    fun recordBridgeFailure(nowMono: Long, isConfigFallback: Boolean): BridgeFailureLogAction {
        lastFailureMono = nowMono
        failureCount = (failureCount + 1).coerceAtMost(backoffScheduleMs.size)
        if (xspWorking) {
            return if (!softErrorLogged) {
                softErrorLogged = true
                BridgeFailureLogAction.LOG_XSP_SOFT
            } else {
                BridgeFailureLogAction.SUPPRESS
            }
        }
        if (!isConfigFallback) {
            return if (!softErrorLogged) {
                softErrorLogged = true
                BridgeFailureLogAction.LOG_BACKGROUND_SOFT
            } else {
                BridgeFailureLogAction.SUPPRESS
            }
        }
        return if (!configErrorLogged) {
            configErrorLogged = true
            BridgeFailureLogAction.LOG_CONFIG_ERROR
        } else {
            BridgeFailureLogAction.SUPPRESS
        }
    }

    @Synchronized
    fun clearBridgeFailure() {
        lastFailureMono = -1L
        failureCount = 0
        configErrorLogged = false
        softErrorLogged = false
    }

    @Synchronized
    fun resetBackoffOnly() {
        lastFailureMono = -1L
        failureCount = 0
    }
}

/**
 * 哔哩哔哩（手机版 / 平板 HD 版）宿主进程侧的配置同步与本地持久化客户端（三层容错架构）：
 * 1. Tier 1: LSPosed XSharedPreferences 直读（零 IPC、零自启动权限、强杀模块进程后依然实时热同步）；
 * 2. Tier 2: BridgeProvider Binder IPC 降级（仅当 XSharedPreferences 不可读时调用，带失败退避防刷屏）；
 * 3. Tier 3: 宿主进程私有配置与今日用量镜像缓存（前两层均不可用时恢复上次生效配置，绝不回退默认）。
 */
object HostBridgeClient {

    private const val HOST_TIMER_PREFS = "bili_focus_timer_v2"
    private const val HOST_CONFIG_CACHE_PREFS = "bili_focus_config_cache_v1"
    private const val HOST_USAGE_CACHE_PREFS = "bili_focus_usage_cache_v1"

    private const val K_STARTED_WALL = "sw"
    private const val K_STARTED_MONO = "sm"
    private const val K_BROWSE_WALL = "bw"
    private const val K_BROWSE_MONO = "bm"
    private const val K_CD_WALL = "cw"
    private const val K_CD_MONO = "cm"
    private const val K_PLANNED = "pm"
    private const val K_SETTLED = "st"

    private const val K_USAGE_DAY = "day"
    private const val K_USAGE_INTERCEPT = "intercept"
    private const val K_USAGE_SESSIONS = "sessions"
    private const val K_USAGE_MINUTES = "minutes"
    private const val K_USAGE_EARLY = "early"

    private const val VERSION_POLL_INTERVAL_MS = 1_500L
    private const val HEARTBEAT_RETRY_INTERVAL_MS = 30_000L
    private const val INTERCEPT_THROTTLE_MS = 3_000L

    @Volatile var appContext: Context? = null
        private set
    @Volatile var config: ModuleConfig = ModuleConfig()
        private set
    @Volatile var timerSnapshot: TimerSnapshot = TimerSnapshot()
        private set
    @Volatile var todayUsage: DailyUsageRecord = DailyUsageRecord("")
        private set

    @Volatile private var configLoaded: Boolean = false
    @Volatile private var configLoadedFromLive: Boolean = false
    @Volatile private var lastLoadedVersion: Long = -1L
    @Volatile private var lastVersionPollMono: Long = 0L
    @Volatile private var lastHeartbeatAttemptMono: Long = 0L
    @Volatile private var lastInterceptReportMono: Long = 0L
    @Volatile private var timerLoadedFromDisk: Boolean = false
    @Volatile private var usageLoadedFromDisk: Boolean = false
    @Volatile private var usageSyncedFromBridge: Boolean = false
    @Volatile private var moduleSystemIsEnglish: Boolean? = null
    @Volatile private var xSharedPrefs: XSharedPreferences? = null

    private val heartbeatSucceeded = AtomicBoolean(false)
    private val fallbackState = BridgeFallbackState()

    /**
     * 优先使用模块进程（BridgeProvider）下发的系统语言判定结果，彻底避开 B 站宿主进程覆写
     * Locale.setDefault / Per-App Locale 造成的「跟随系统」语言分裂。
     */
    fun systemLocale(): Locale = try {
        val locales = Resources.getSystem().configuration.locales
        if (!locales.isEmpty) locales.get(0) ?: Locale.getDefault() else Locale.getDefault()
    } catch (_: Throwable) {
        Locale.getDefault()
    }

    fun resolveStrings(language: AppLanguage = config.language): AppStrings = when (language) {
        AppLanguage.ZH -> AppStrings.ZH
        AppLanguage.EN -> AppStrings.EN
        AppLanguage.SYSTEM -> {
            val isEn = moduleSystemIsEnglish ?: AppLanguage.SYSTEM.resolveIsEnglish(systemLocale())
            if (isEn) AppStrings.EN else AppStrings.ZH
        }
    }

    /**
     * 在 handleLoadPackage 最早阶段调用（无需宿主 Context）：
     * 通过 LSPosed XSharedPreferences 预加载配置并立即初始化 XLog 策略，彻底避免注入期日志刷屏。
     */
    fun preloadConfig() {
        synchronized(this) {
            val xspCfg = readFromXSharedPreferencesLocked()
            fallbackState.onXspReadResult(xspCfg != null)
            if (xspCfg != null) {
                applyLoadedConfigLocked(
                    parsed = xspCfg,
                    source = "XSharedPreferences",
                    isLiveSource = true,
                    persistToHostCache = false
                )
            } else {
                XLog.configure(config.logMode, config.logMaxEntries)
            }
        }
    }

    fun attachContext(ctx: Context?) {
        if (ctx == null) return
        val app = ctx.applicationContext ?: ctx
        val firstAttach: Boolean
        synchronized(this) {
            firstAttach = appContext == null
            if (firstAttach) {
                appContext = app
                if (configLoadedFromLive) {
                    persistConfigToHostCache(app, config)
                } else if (!configLoaded) {
                    loadConfigFromHostCache(app)?.let { cached ->
                        applyLoadedConfigLocked(
                            parsed = cached,
                            source = "HostCache",
                            isLiveSource = false,
                            persistToHostCache = false
                        )
                    }
                }
            }
        }
        if (firstAttach) {
            loadTimerFromHostPrefs(app)
            loadUsageFromHostPrefs(app)
            refreshConfigIfNeeded(force = true)
            reportHeartbeatIfNeeded()
        }
    }

    fun refreshConfigIfNeeded(force: Boolean = false, bypassThrottle: Boolean = false): Boolean {
        val nowMono = SystemClock.elapsedRealtime()
        if (!force && !bypassThrottle && (nowMono - lastVersionPollMono) < VERSION_POLL_INTERVAL_MS) {
            return false
        }
        lastVersionPollMono = nowMono

        return synchronized(this) {
            val ctx = appContext

            // Tier 1: LSPosed XSharedPreferences 直读（无需唤醒模块进程、免自启动权限）
            val xspCfg = readFromXSharedPreferencesLocked()
            val xspJustFailed = fallbackState.onXspReadResult(xspCfg != null)
            if (xspCfg != null) {
                val prevLiveVersion = if (configLoadedFromLive) config.configVersion else -1L
                val changed = applyLoadedConfigLocked(
                    parsed = xspCfg,
                    source = "XSharedPreferences",
                    isLiveSource = true,
                    persistToHostCache = true
                )
                if (prevLiveVersion > 0L && xspCfg.configVersion != prevLiveVersion) {
                    resetBridgeBackoffForLiveChange()
                }
                if (ctx != null && !isBridgeInBackoff(nowMono) && (changed || !usageSyncedFromBridge)) {
                    refreshTodayUsageLocked(ctx, nowMono)
                }
                return@synchronized changed
            }

            // Tier 2: BridgeProvider Binder IPC 降级（仅当 XSharedPreferences 不可用时调用，带退避）
            if (ctx != null && (force || xspJustFailed || !isBridgeInBackoff(nowMono))) {
                val (bridgeCfg, sysLangChanged) = readFromBridgeProviderLocked(ctx, force, nowMono)
                if (bridgeCfg != null) {
                    val changed = applyLoadedConfigLocked(
                        parsed = bridgeCfg,
                        source = "BridgeProvider",
                        isLiveSource = true,
                        persistToHostCache = true
                    )
                    refreshTodayUsageLocked(ctx, nowMono)
                    return@synchronized changed || sysLangChanged
                }
                if (sysLangChanged) return@synchronized true
            }

            // Tier 3: 宿主本地镜像缓存兜底（避免在后台自启受限时退回硬编码默认配置）
            if (!configLoaded && ctx != null) {
                val cached = loadConfigFromHostCache(ctx)
                if (cached != null) {
                    return@synchronized applyLoadedConfigLocked(
                        parsed = cached,
                        source = "HostCache",
                        isLiveSource = false,
                        persistToHostCache = false
                    )
                }
            }

            false
        }
    }

    private fun getOrCreateXspLocked(): XSharedPreferences? {
        xSharedPrefs?.let { return it }
        return try {
            val xsp = XSharedPreferences(BuildConfig.APPLICATION_ID, ModuleConfig.PREFS_NAME)
            try { xsp.makeWorldReadable() } catch (_: Throwable) {}
            xSharedPrefs = xsp
            xsp
        } catch (_: Throwable) {
            null
        }
    }

    private fun readFromXSharedPreferencesLocked(): ModuleConfig? {
        val xsp = getOrCreateXspLocked() ?: return null
        return try {
            val file = try { xsp.file } catch (_: Throwable) { null }
            if (file == null || !file.canRead()) {
                xSharedPrefs = null
                return null
            }
            xsp.reload()
            if (!xsp.contains(BridgeContract.KEY_CONFIG_VERSION) && xsp.all.isEmpty()) {
                xSharedPrefs = null
                return null
            }
            BridgeContract.prefsToConfig(xsp)
        } catch (_: Throwable) {
            xSharedPrefs = null
            null
        }
    }

    private fun readFromBridgeProviderLocked(
        ctx: Context,
        force: Boolean,
        nowMono: Long
    ): Pair<ModuleConfig?, Boolean> {
        return try {
            val cr = ctx.contentResolver
            var sysLangChanged = false
            if (!force && configLoadedFromLive && lastLoadedVersion >= 0L) {
                val verRes = cr.call(BridgeContract.AUTHORITY_URI, BridgeContract.METHOD_GET_VERSION, null, null)
                if (verRes == null) {
                    markBridgeFailed(nowMono, null, isConfigFallback = true)
                    return null to false
                }
                clearBridgeFailure()
                val prevSysEn = moduleSystemIsEnglish
                if (verRes.containsKey(BridgeContract.KEY_SYSTEM_IS_ENGLISH)) {
                    moduleSystemIsEnglish = verRes.getBoolean(BridgeContract.KEY_SYSTEM_IS_ENGLISH)
                }
                sysLangChanged = config.language == AppLanguage.SYSTEM && prevSysEn != null && prevSysEn != moduleSystemIsEnglish
                val remoteVer = verRes.getLong(BridgeContract.KEY_CONFIG_VERSION, -1L)
                if (remoteVer == lastLoadedVersion) {
                    return null to sysLangChanged
                }
            }

            val cfgBundle = cr.call(BridgeContract.AUTHORITY_URI, BridgeContract.METHOD_GET_CONFIG, null, null)
            if (cfgBundle != null) {
                clearBridgeFailure()
                val prevSysEn = moduleSystemIsEnglish
                if (cfgBundle.containsKey(BridgeContract.KEY_SYSTEM_IS_ENGLISH)) {
                    moduleSystemIsEnglish = cfgBundle.getBoolean(BridgeContract.KEY_SYSTEM_IS_ENGLISH)
                }
                sysLangChanged = sysLangChanged ||
                    (config.language == AppLanguage.SYSTEM && prevSysEn != null && prevSysEn != moduleSystemIsEnglish)
                BridgeContract.bundleToConfig(cfgBundle) to sysLangChanged
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = true)
                null to false
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = true)
            null to false
        }
    }

    private fun applyLoadedConfigLocked(
        parsed: ModuleConfig,
        source: String,
        isLiveSource: Boolean,
        persistToHostCache: Boolean
    ): Boolean {
        val changed = !configLoaded || parsed != config || parsed.configVersion != lastLoadedVersion
        config = parsed
        configLoaded = true
        if (isLiveSource) {
            configLoadedFromLive = true
        }
        lastLoadedVersion = parsed.configVersion
        XLog.configure(parsed.logMode, parsed.logMaxEntries)
        if (persistToHostCache) {
            appContext?.let { persistConfigToHostCache(it, parsed) }
        }
        if (changed) {
            XLog.i(
                "配置同步完成 source=$source ver=${parsed.configVersion} master=${parsed.masterEnabled} " +
                    "perm=${parsed.permanentBlockMode} adaptive=${parsed.adaptiveOverlayTheme} " +
                    "hideSearch=${parsed.hideSearchHint} hideBottom=${parsed.hideMallTab}/${parsed.hidePublishButton}/${parsed.hideDynamicTab} " +
                    "default=${parsed.defaultSessionMinutes}m cooldown=${parsed.cooldownMinutes}m " +
                    "log=${parsed.logMode.id}/${parsed.logMaxEntries}"
            )
        }
        return changed
    }

    private fun isBridgeInBackoff(nowMono: Long): Boolean = fallbackState.isInBackoff(nowMono)

    private fun markBridgeFailed(nowMono: Long, t: Throwable?, isConfigFallback: Boolean) {
        when (fallbackState.recordBridgeFailure(nowMono, isConfigFallback)) {
            BridgeFailureLogAction.LOG_XSP_SOFT ->
                XLog.d("BridgeProvider 暂不可达（XSharedPreferences 已生效，跳过后台统计上报）: ${t?.message ?: "null"}")
            BridgeFailureLogAction.LOG_BACKGROUND_SOFT ->
                XLog.d("BridgeProvider 后台上报暂不可达（已进入退避）: ${t?.message ?: "null"}")
            BridgeFailureLogAction.LOG_CONFIG_ERROR -> {
                if (t != null) {
                    XLog.e("BridgeProvider 暂不可达（已启用本地缓存/退避，不会重复刷屏）", t)
                } else {
                    XLog.e("BridgeProvider 返回空结果（已启用本地缓存/退避，不会重复刷屏）")
                }
            }
            BridgeFailureLogAction.SUPPRESS -> Unit
        }
    }

    private fun clearBridgeFailure() {
        fallbackState.clearBridgeFailure()
    }

    private fun resetBridgeBackoffForLiveChange() {
        fallbackState.resetBackoffOnly()
        lastHeartbeatAttemptMono = 0L
    }

    fun saveTimerOnSessionStart(snapshot: TimerSnapshot) {
        timerSnapshot = snapshot
        val ctx = appContext ?: return
        persistTimerToHostPrefs(ctx, snapshot)
        val dayKey = DisciplineEngine.computeDayKey(System.currentTimeMillis(), config.dayResetHour)
        val localNext = normalizeDay(todayUsage, dayKey).let { it.copy(sessionsCount = it.sessionsCount + 1) }
        updateTodayUsageLocally(localNext)

        val nowMono = SystemClock.elapsedRealtime()
        if (isBridgeInBackoff(nowMono)) return
        try {
            val res = ctx.contentResolver.call(
                BridgeContract.AUTHORITY_URI,
                BridgeContract.METHOD_REPORT_SESSION_START,
                null,
                BridgeContract.timerToBundle(snapshot)
            )
            if (res != null) {
                clearBridgeFailure()
                val remote = BridgeContract.bundleToUsage(res, dayKey)
                updateTodayUsageLocally(mergeUsage(localNext, remote, dayKey))
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = false)
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = false)
        }
    }

    fun saveTimerOnSessionSettle(
        snapshot: TimerSnapshot,
        startedAtMs: Long,
        plannedMinutes: Int,
        actualMinutes: Int,
        endedEarly: Boolean
    ) {
        timerSnapshot = snapshot
        val ctx = appContext ?: return
        persistTimerToHostPrefs(ctx, snapshot)
        val dayKey = DisciplineEngine.computeDayKey(System.currentTimeMillis(), config.dayResetHour)
        val localNext = normalizeDay(todayUsage, dayKey).let {
            it.copy(
                browsedMinutes = it.browsedMinutes + actualMinutes.coerceAtLeast(0),
                earlyEndedCount = it.earlyEndedCount + if (endedEarly) 1 else 0
            )
        }
        updateTodayUsageLocally(localNext)

        val nowMono = SystemClock.elapsedRealtime()
        if (isBridgeInBackoff(nowMono)) return
        try {
            val extras = BridgeContract.timerToBundle(snapshot).apply {
                putLong(BridgeContract.KEY_STARTED_WALL_MS, startedAtMs)
                putInt(BridgeContract.KEY_PLANNED_MIN, plannedMinutes)
                putInt(BridgeContract.KEY_ACTUAL_MIN, actualMinutes)
                putBoolean(BridgeContract.KEY_ENDED_EARLY, endedEarly)
            }
            val res = ctx.contentResolver.call(
                BridgeContract.AUTHORITY_URI,
                BridgeContract.METHOD_REPORT_SESSION_SETTLE,
                null,
                extras
            )
            if (res != null) {
                clearBridgeFailure()
                val remote = BridgeContract.bundleToUsage(res, dayKey)
                updateTodayUsageLocally(mergeUsage(localNext, remote, dayKey))
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = false)
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = false)
        }
    }

    fun reportInterceptIfDue() {
        val ctx = appContext ?: return
        val nowMono = SystemClock.elapsedRealtime()
        if (nowMono - lastInterceptReportMono < INTERCEPT_THROTTLE_MS) return
        lastInterceptReportMono = nowMono

        val dayKey = DisciplineEngine.computeDayKey(System.currentTimeMillis(), config.dayResetHour)
        val localNext = normalizeDay(todayUsage, dayKey).let { it.copy(interceptedCount = it.interceptedCount + 1) }
        updateTodayUsageLocally(localNext)

        if (isBridgeInBackoff(nowMono)) return
        try {
            val res = ctx.contentResolver.call(
                BridgeContract.AUTHORITY_URI,
                BridgeContract.METHOD_REPORT_INTERCEPT,
                null,
                null
            )
            if (res != null) {
                clearBridgeFailure()
                val remote = BridgeContract.bundleToUsage(res, dayKey)
                updateTodayUsageLocally(mergeUsage(localNext, remote, dayKey))
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = false)
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = false)
        }
    }

    private fun refreshTodayUsageLocked(ctx: Context, nowMono: Long) {
        val dayKey = DisciplineEngine.computeDayKey(System.currentTimeMillis(), config.dayResetHour)
        if (todayUsage.dayKey != dayKey) {
            updateTodayUsageLocally(DailyUsageRecord(dayKey))
        }
        try {
            val res = ctx.contentResolver.call(
                BridgeContract.AUTHORITY_URI,
                BridgeContract.METHOD_GET_TODAY_USAGE,
                null,
                null
            )
            if (res != null) {
                clearBridgeFailure()
                usageSyncedFromBridge = true
                val remote = BridgeContract.bundleToUsage(res, dayKey)
                updateTodayUsageLocally(mergeUsage(todayUsage, remote, dayKey))
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = false)
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = false)
        }
    }

    fun reportHeartbeatIfNeeded(force: Boolean = false) {
        val ctx = appContext ?: return
        if (heartbeatSucceeded.get()) return
        val nowMono = SystemClock.elapsedRealtime()
        if (!force && lastHeartbeatAttemptMono > 0L && (nowMono - lastHeartbeatAttemptMono) < HEARTBEAT_RETRY_INTERVAL_MS) {
            return
        }
        if (!force && isBridgeInBackoff(nowMono)) return
        lastHeartbeatAttemptMono = nowMono
        try {
            val pm = ctx.packageManager
            val pkg = ctx.packageName
            val pInfo = pm.getPackageInfo(pkg, 0)
            val rawVerName = pInfo.versionName ?: ""
            val displayVerName = if (pkg == ModuleConfig.TARGET_PACKAGE_HD && !rawVerName.startsWith("HD ", ignoreCase = true)) {
                "HD $rawVerName".trim()
            } else {
                rawVerName
            }
            val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else {
                @Suppress("DEPRECATION")
                pInfo.versionCode.toLong()
            }
            val extras = Bundle().apply {
                putString(BridgeContract.KEY_HOST_VERSION_NAME, displayVerName)
                putLong(BridgeContract.KEY_HOST_VERSION_CODE, verCode)
                putString(BridgeContract.KEY_HOST_PACKAGE, pkg)
                putInt(BridgeContract.KEY_HOST_PID, Process.myPid())
                putLong(BridgeContract.KEY_TIMESTAMP_MS, System.currentTimeMillis())
            }
            val res = ctx.contentResolver.call(
                BridgeContract.AUTHORITY_URI,
                BridgeContract.METHOD_REPORT_HEARTBEAT,
                null,
                extras
            )
            if (res != null) {
                heartbeatSucceeded.set(true)
                clearBridgeFailure()
            } else {
                markBridgeFailed(nowMono, null, isConfigFallback = false)
            }
        } catch (t: Throwable) {
            markBridgeFailed(nowMono, t, isConfigFallback = false)
        }
    }

    private fun normalizeDay(rec: DailyUsageRecord, targetDay: String): DailyUsageRecord =
        if (rec.dayKey == targetDay) rec else DailyUsageRecord(targetDay)

    private fun mergeUsage(local: DailyUsageRecord, remote: DailyUsageRecord, dayKey: String): DailyUsageRecord {
        val l = normalizeDay(local, dayKey)
        val r = normalizeDay(remote, dayKey)
        return DailyUsageRecord(
            dayKey = dayKey,
            interceptedCount = maxOf(l.interceptedCount, r.interceptedCount),
            sessionsCount = maxOf(l.sessionsCount, r.sessionsCount),
            browsedMinutes = maxOf(l.browsedMinutes, r.browsedMinutes),
            earlyEndedCount = maxOf(l.earlyEndedCount, r.earlyEndedCount)
        )
    }

    private fun loadUsageFromHostPrefs(ctx: Context) {
        if (usageLoadedFromDisk) return
        usageLoadedFromDisk = true
        try {
            val sp = ctx.getSharedPreferences(HOST_USAGE_CACHE_PREFS, Context.MODE_PRIVATE)
            val savedDay = sp.getString(K_USAGE_DAY, "") ?: ""
            val todayKey = DisciplineEngine.computeDayKey(System.currentTimeMillis(), config.dayResetHour)
            todayUsage = if (savedDay == todayKey) {
                DailyUsageRecord(
                    dayKey = savedDay,
                    interceptedCount = sp.getInt(K_USAGE_INTERCEPT, 0),
                    sessionsCount = sp.getInt(K_USAGE_SESSIONS, 0),
                    browsedMinutes = sp.getInt(K_USAGE_MINUTES, 0),
                    earlyEndedCount = sp.getInt(K_USAGE_EARLY, 0)
                )
            } else {
                DailyUsageRecord(todayKey)
            }
        } catch (_: Throwable) {}
    }

    private fun updateTodayUsageLocally(rec: DailyUsageRecord) {
        todayUsage = rec
        usageLoadedFromDisk = true
        val ctx = appContext ?: return
        try {
            ctx.getSharedPreferences(HOST_USAGE_CACHE_PREFS, Context.MODE_PRIVATE).edit()
                .putString(K_USAGE_DAY, rec.dayKey)
                .putInt(K_USAGE_INTERCEPT, rec.interceptedCount)
                .putInt(K_USAGE_SESSIONS, rec.sessionsCount)
                .putInt(K_USAGE_MINUTES, rec.browsedMinutes)
                .putInt(K_USAGE_EARLY, rec.earlyEndedCount)
                .apply()
        } catch (_: Throwable) {}
    }

    private fun loadConfigFromHostCache(ctx: Context): ModuleConfig? = try {
        val sp = ctx.getSharedPreferences(HOST_CONFIG_CACHE_PREFS, Context.MODE_PRIVATE)
        if (!sp.contains(BridgeContract.KEY_CONFIG_VERSION)) null
        else BridgeContract.prefsToConfig(sp)
    } catch (_: Throwable) {
        null
    }

    private fun persistConfigToHostCache(ctx: Context, cfg: ModuleConfig) {
        try {
            val editor = ctx.getSharedPreferences(HOST_CONFIG_CACHE_PREFS, Context.MODE_PRIVATE).edit()
            BridgeContract.writeConfigToEditor(editor, cfg).apply()
        } catch (_: Throwable) {}
    }

    private fun loadTimerFromHostPrefs(ctx: Context) {
        if (timerLoadedFromDisk) return
        timerLoadedFromDisk = true
        try {
            val sp = ctx.getSharedPreferences(HOST_TIMER_PREFS, Context.MODE_PRIVATE)
            timerSnapshot = TimerSnapshot(
                sessionStartedWallMs = sp.getLong(K_STARTED_WALL, 0L),
                sessionStartedElapsedMs = sp.getLong(K_STARTED_MONO, 0L),
                browseUntilWallMs = sp.getLong(K_BROWSE_WALL, 0L),
                browseUntilElapsedMs = sp.getLong(K_BROWSE_MONO, 0L),
                cooldownUntilWallMs = sp.getLong(K_CD_WALL, 0L),
                cooldownUntilElapsedMs = sp.getLong(K_CD_MONO, 0L),
                plannedMinutes = sp.getInt(K_PLANNED, 0),
                settled = sp.getBoolean(K_SETTLED, true)
            )
        } catch (_: Throwable) {}
    }

    private fun persistTimerToHostPrefs(ctx: Context, s: TimerSnapshot) {
        try {
            ctx.getSharedPreferences(HOST_TIMER_PREFS, Context.MODE_PRIVATE).edit()
                .putLong(K_STARTED_WALL, s.sessionStartedWallMs)
                .putLong(K_STARTED_MONO, s.sessionStartedElapsedMs)
                .putLong(K_BROWSE_WALL, s.browseUntilWallMs)
                .putLong(K_BROWSE_MONO, s.browseUntilElapsedMs)
                .putLong(K_CD_WALL, s.cooldownUntilWallMs)
                .putLong(K_CD_MONO, s.cooldownUntilElapsedMs)
                .putInt(K_PLANNED, s.plannedMinutes)
                .putBoolean(K_SETTLED, s.settled)
                .apply()
        } catch (_: Throwable) {}
    }
}
