package io.github.bilihomehider

import android.util.Log
import de.robv.android.xposed.XposedBridge

/**
 * 轻量日志工具：同时写 LSPosed 日志和 logcat。绝不写外部存储、绝不联网。
 */
object XLog {

    fun d(msg: String) {
        try {
            Log.d(Config.LOG_TAG, msg)
        } catch (_: Throwable) { }
        try {
            XposedBridge.log("[${Config.LOG_TAG}] $msg")
        } catch (_: Throwable) { }
    }

    fun e(msg: String, t: Throwable? = null) {
        try {
            Log.e(Config.LOG_TAG, msg, t)
        } catch (_: Throwable) { }
        try {
            XposedBridge.log("[${Config.LOG_TAG}][E] $msg")
            if (t != null) XposedBridge.log(t)
        } catch (_: Throwable) { }
    }
}
