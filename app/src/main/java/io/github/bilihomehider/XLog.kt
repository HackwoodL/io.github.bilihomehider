package io.github.bilihomehider

import android.util.Log
import de.robv.android.xposed.XposedBridge
import io.github.bilihomehider.core.model.LogMode
import io.github.bilihomehider.core.model.ModuleConfig
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class LogEmitDecision {
    EMIT,
    EMIT_TRUNCATION_NOTICE,
    DROP
}

/**
 * 纯 Kotlin 日志配额与级别闸门（不依赖 Android/Xposed 运行时，便于完整单元测试）。
 */
class LogPolicyGate(
    initialMode: LogMode = ModuleConfig.DEFAULT_LOG_MODE,
    initialMaxEntries: Int = ModuleConfig.DEFAULT_LOG_MAX_ENTRIES,
    private val errorsOnlyHardCap: Int = ERRORS_ONLY_HARD_CAP
) {
    @Volatile var mode: LogMode = initialMode
        private set
    @Volatile var maxEntries: Int = initialMaxEntries.coerceIn(0, ModuleConfig.MAX_LOG_ENTRIES_CAP)
        private set

    private val verboseEmitted = AtomicInteger(0)
    private val errorsEmitted = AtomicInteger(0)
    private val limitNoticeSent = AtomicBoolean(false)
    private val policyGeneration = AtomicInteger(0)

    fun generation(): Int = policyGeneration.get()

    @Synchronized
    fun configure(newMode: LogMode, newMaxEntries: Int) {
        val safeMax = newMaxEntries.coerceIn(0, ModuleConfig.MAX_LOG_ENTRIES_CAP)
        val changed = (mode != newMode) || (maxEntries != safeMax)
        if (changed) {
            verboseEmitted.set(0)
            errorsEmitted.set(0)
            limitNoticeSent.set(false)
            policyGeneration.incrementAndGet()
        }
        maxEntries = safeMax
        mode = newMode
    }

    @Synchronized
    fun resetCounter() {
        verboseEmitted.set(0)
        errorsEmitted.set(0)
        limitNoticeSent.set(false)
        policyGeneration.incrementAndGet()
    }

    fun isVerboseAvailable(): Boolean =
        mode == LogMode.VERBOSE && (maxEntries <= 0 || verboseEmitted.get() < maxEntries)

    fun activeCapForNotice(): Int = when (mode) {
        LogMode.ERRORS_ONLY -> errorsOnlyHardCap
        LogMode.VERBOSE -> maxEntries
        LogMode.OFF -> 0
    }

    fun acquireSlot(level: Char): LogEmitDecision = when (mode) {
        LogMode.OFF -> LogEmitDecision.DROP
        LogMode.ERRORS_ONLY -> {
            if (level != 'E') {
                LogEmitDecision.DROP
            } else {
                val count = errorsEmitted.incrementAndGet()
                when {
                    count <= errorsOnlyHardCap -> LogEmitDecision.EMIT
                    limitNoticeSent.compareAndSet(false, true) -> LogEmitDecision.EMIT_TRUNCATION_NOTICE
                    else -> LogEmitDecision.DROP
                }
            }
        }
        LogMode.VERBOSE -> {
            val limit = maxEntries
            if (limit <= 0) {
                LogEmitDecision.EMIT
            } else {
                val count = verboseEmitted.incrementAndGet()
                when {
                    count <= limit -> LogEmitDecision.EMIT
                    limitNoticeSent.compareAndSet(false, true) -> LogEmitDecision.EMIT_TRUNCATION_NOTICE
                    else -> LogEmitDecision.DROP
                }
            }
        }
    }

    companion object {
        const val ERRORS_ONLY_HARD_CAP = 50
    }
}

/**
 * 可配置轻量日志工具：受控写入 logcat 与 LSPosed 日志，绝不写外存、绝不联网。
 */
object XLog {

    private val gate = LogPolicyGate()

    fun configure(mode: LogMode, maxEntries: Int) {
        gate.configure(mode, maxEntries)
    }

    fun resetCounter() {
        gate.resetCounter()
    }

    fun policyGeneration(): Int = gate.generation()

    fun isVerboseAvailable(): Boolean = gate.isVerboseAvailable()

    fun i(msg: String) = emit('I', msg)

    fun d(msg: String) = emit('D', msg)

    fun e(msg: String, t: Throwable? = null) = emit('E', msg, t)

    private fun emit(level: Char, msg: String, t: Throwable? = null) {
        when (gate.acquireSlot(level)) {
            LogEmitDecision.DROP -> return
            LogEmitDecision.EMIT_TRUNCATION_NOTICE -> {
                val cap = gate.activeCapForNotice()
                val notice = "日志已达到单进程上限（$cap 条），后续自动静默（切换策略或重启宿主后重置）"
                writeRaw('I', notice, null)
            }
            LogEmitDecision.EMIT -> writeRaw(level, msg, t)
        }
    }

    private fun writeRaw(level: Char, msg: String, t: Throwable?) {
        try {
            when (level) {
                'I' -> Log.i(ModuleConfig.LOG_TAG, msg)
                'D' -> Log.d(ModuleConfig.LOG_TAG, msg)
                'E' -> Log.e(ModuleConfig.LOG_TAG, msg, t)
            }
        } catch (_: Throwable) {}
        try {
            when (level) {
                'E' -> {
                    XposedBridge.log("[${ModuleConfig.LOG_TAG}][E] $msg")
                    if (t != null) XposedBridge.log(t)
                }
                else -> XposedBridge.log("[${ModuleConfig.LOG_TAG}] $msg")
            }
        } catch (_: Throwable) {}
    }
}
