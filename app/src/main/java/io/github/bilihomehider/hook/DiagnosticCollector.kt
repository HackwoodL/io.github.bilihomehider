package io.github.bilihomehider.hook

import android.view.View
import io.github.bilihomehider.XLog
import io.github.bilihomehider.core.logic.BiliFeedMatcher

object DiagnosticCollector {
    private const val MAX_DUMPS = 60
    @Volatile private var dumpCount = 0

    fun maybeDump(
        root: View,
        fragName: String,
        parentName: String?,
        method: String,
        match: BiliFeedMatcher.MatchResult
    ) {
        if (!HostBridgeClient.config.diagnosticEnabled) return
        if (dumpCount >= MAX_DUMPS) return
        dumpCount++
        val loc = IntArray(2)
        try { root.getLocationOnScreen(loc) } catch (_: Throwable) {}
        val bounds = "[${loc[0]},${loc[1]}][${loc[0] + root.width},${loc[1] + root.height}]"
        XLog.i("DIAG #$dumpCount $method frag=$fragName parent=$parentName match=$match rootCls=${root.javaClass.simpleName} bounds=$bounds")
    }
}
