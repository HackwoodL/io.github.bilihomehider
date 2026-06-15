package io.github.bilihomehider

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * 模块开关界面（纯代码 UI，无额外依赖）。
 * 用 MODE_WORLD_READABLE 写 SharedPreferences，让 B 站进程能跨进程读到。
 */
class SettingsActivity : Activity() {

    @Suppress("DEPRECATION")
    private fun openPrefs(): SharedPreferences {
        return try {
            getSharedPreferences(Config.PREFS_NAME, Context.MODE_WORLD_READABLE)
        } catch (e: SecurityException) {
            getSharedPreferences(Config.PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = openPrefs()
        val pad = dp(20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(32), pad, pad)
        }

        val title = TextView(this).apply {
            text = "B 站首页屏蔽"
            textSize = 22f
            setTextColor(Color.BLACK)
        }

        val sw = Switch(this).apply {
            text = "  隐藏首页推荐信息流"
            textSize = 18f
            isChecked = prefs.getBoolean(Config.KEY_ENABLED, Config.DEFAULT_ENABLED)
            setPadding(0, dp(24), 0, dp(24))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(Config.KEY_ENABLED, checked).apply()
            }
        }

        val note = TextView(this).apply {
            text = buildString {
                appendLine("· 本模块只做客户端 UI 隐藏，不碰网络层、不改埋点/签名。")
                appendLine("· 搜索、分区、动态、我的、视频详情均不受影响。")
                appendLine()
                appendLine("· 改动开关后，回到 B 站重新进入首页即可生效；")
                appendLine("  若不生效，请彻底退出 B 站后重新打开。")
            }
            textSize = 14f
            setTextColor(Color.DKGRAY)
            gravity = Gravity.START
        }

        root.addView(title)
        root.addView(sw)
        root.addView(note)

        val scroll = ScrollView(this).apply {
            addView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        setContentView(scroll)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
