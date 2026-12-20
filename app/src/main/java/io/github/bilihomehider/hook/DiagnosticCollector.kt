package io.github.bilihomehider.hook

import android.view.View
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.logic.BiliFeedMatcher
import java.util.concurrent.atomic.AtomicInteger

object DiagnosticCollector {
    private const val MAX_DUMPS_PER_GENERATION = 60
    private val lastGeneration = AtomicInteger(-1)
    private val dumpCount = AtomicInteger(0)

    fun maybeDump(
        root: View,
        fragName: String,
        parentName: String?,
        method: String,
        match: BiliFeedMatcher.MatchResult
    ) {
        if (!HostBridgeClient.config.diagnosticEnabled || !XLog.isVerboseAvailable()) return
        val gen = XLog.policyGeneration()
        val prevGen = lastGeneration.get()
        if (prevGen != gen && lastGeneration.compareAndSet(prevGen, gen)) {
            dumpCount.set(0)
        }
        val seq = dumpCount.incrementAndGet()
        if (seq > MAX_DUMPS_PER_GENERATION) return
        val loc = IntArray(2)
        try { root.getLocationOnScreen(loc) } catch (_: Throwable) {}
        val bounds = "[${loc[0]},${loc[1]}][${loc[0] + root.width},${loc[1] + root.height}]"
        XLog.d("DIAG #$seq $method frag=$fragName parent=$parentName match=$match rootCls=${root.javaClass.simpleName} bounds=$bounds")
    }
}
