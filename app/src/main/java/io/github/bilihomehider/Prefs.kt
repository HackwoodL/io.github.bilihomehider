package io.github.bilihomehider

import de.robv.android.xposed.XSharedPreferences

/**
 * 在被 Hook 的 B 站进程里跨进程读取开关状态。
 */
object Prefs {

    private val prefs: XSharedPreferences by lazy {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Config.PREFS_NAME).apply {
            try {
                makeWorldReadable()
            } catch (_: Throwable) { }
        }
    }

    fun isEnabled(): Boolean {
        return try {
            prefs.reload()
            prefs.getBoolean(Config.KEY_ENABLED, Config.DEFAULT_ENABLED)
        } catch (t: Throwable) {
            Config.DEFAULT_ENABLED
        }
    }
}
