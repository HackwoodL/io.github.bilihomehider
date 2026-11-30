package io.github.bilihomehider.hook

import android.media.AudioTrack
import android.os.SystemClock
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.bilihomehider.XLog
import java.util.Collections
import java.util.WeakHashMap

/**
 * 哔哩哔哩四层焦点门控静音器（纯主进程客户端音量控制）：
 * 1. tv.danmaku.ijk.media.player.IjkMediaPlayer（跨 Binder 调用 :ijkservice 子进程播音，必须在主进程归零音量）
 * 2. com.bilibili.ijk.player.IJKMediaPlayer（释放后调用会抛 PlayerReleasedException，先检 _isReleased 再操作）
 * 3. com.bilibili.bililive.blps.core.business.player.AbsLivePlayer（直播流播放器 setMuteState）
 * 4. android.media.AudioTrack 终极兜底
 *
 * 仅在 MainActivityV2 处于首页且屏蔽生效时静音；切入视频详情、直播间、搜索、动态或开启放风立即恢复 1f 音量。
 */
class BiliAudioSilencer {

    @Volatile var muted: Boolean = false
        private set

    private val ijkLegacyPlayers = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val ijkModernPlayers = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val livePlayers = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val audioTracks = Collections.newSetFromMap(WeakHashMap<AudioTrack, Boolean>())
    @Volatile private var lastEnforceMono = 0L

    fun install(classLoader: ClassLoader) {
        installIjkLegacyHooks(classLoader)
        installIjkModernHooks(classLoader)
        installLivePlayerHooks(classLoader)
        installAudioTrackHooks()
    }

    fun setMuted(mute: Boolean, force: Boolean = false) {
        val stateChanged = muted != mute
        muted = mute
        val nowMono = SystemClock.elapsedRealtime()
        if (!stateChanged && !force && (nowMono - lastEnforceMono) < ENFORCE_THROTTLE_MS) {
            return
        }
        lastEnforceMono = nowMono
        if (mute) {
            enforceMuteAll()
        } else {
            restoreAll()
        }
    }

    private fun installIjkLegacyHooks(classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(HookAnchors.IJK_LEGACY_PLAYER_CLASS, classLoader) ?: return
        try {
            XposedBridge.hookAllConstructors(clazz, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val p = param.thisObject ?: return
                    synchronized(ijkLegacyPlayers) { ijkLegacyPlayers.add(p) }
                    if (muted) applyIjkLegacyVolume(p, 0f)
                }
            })
            for (m in listOf("start", "prepareAsync", "setDisplay", "setSurface")) {
                try {
                    XposedBridge.hookAllMethods(clazz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            synchronized(ijkLegacyPlayers) { ijkLegacyPlayers.add(p) }
                            if (muted) applyIjkLegacyVolume(p, 0f)
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            if (muted) applyIjkLegacyVolume(p, 0f)
                        }
                    })
                } catch (_: Throwable) {}
            }
            for (m in listOf("release", "handleRelease")) {
                try {
                    XposedBridge.hookAllMethods(clazz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            synchronized(ijkLegacyPlayers) { ijkLegacyPlayers.remove(p) }
                        }
                    })
                } catch (_: Throwable) {}
            }
            XposedBridge.hookAllMethods(clazz, "setVolume", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!muted) return
                    val args = param.args ?: return
                    for (i in args.indices) {
                        if (args[i] is Float) args[i] = 0f
                    }
                }
            })
            XLog.i("已挂 IjkMediaPlayer 静音钩子（覆盖 :ijkservice 跨进程播音）")
        } catch (t: Throwable) {
            XLog.e("挂载 IjkMediaPlayer Hook 失败", t)
        }
    }

    private fun installIjkModernHooks(classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(HookAnchors.IJK_MODERN_PLAYER_CLASS, classLoader) ?: return
        try {
            XposedBridge.hookAllConstructors(clazz, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val p = param.thisObject ?: return
                    synchronized(ijkModernPlayers) { ijkModernPlayers.add(p) }
                    if (muted) applyIjkModernVolume(p, 0f)
                }
            })
            for (m in listOf("start", "setSurface")) {
                try {
                    XposedBridge.hookAllMethods(clazz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            synchronized(ijkModernPlayers) { ijkModernPlayers.add(p) }
                            if (muted) applyIjkModernVolume(p, 0f)
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            if (muted) applyIjkModernVolume(p, 0f)
                        }
                    })
                } catch (_: Throwable) {}
            }
            XposedBridge.hookAllMethods(clazz, "release", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val p = param.thisObject ?: return
                    synchronized(ijkModernPlayers) { ijkModernPlayers.remove(p) }
                }
            })
            XposedBridge.hookAllMethods(clazz, "setVolume", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!muted) return
                    val args = param.args ?: return
                    for (i in args.indices) {
                        if (args[i] is Float) args[i] = 0f
                    }
                }
            })
            XLog.i("已挂 Bili IJKMediaPlayer 静音钩子（含释放态防护）")
        } catch (t: Throwable) {
            XLog.e("挂载 Bili IJKMediaPlayer Hook 失败", t)
        }
    }

    private fun installLivePlayerHooks(classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(HookAnchors.ABS_LIVE_PLAYER_CLASS, classLoader) ?: return
        try {
            XposedBridge.hookAllConstructors(clazz, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val p = param.thisObject ?: return
                    synchronized(livePlayers) { livePlayers.add(p) }
                    if (muted) applyLiveMute(p, true)
                }
            })
            for (m in listOf("playPage", "resumePlaying")) {
                try {
                    XposedBridge.hookAllMethods(clazz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            synchronized(livePlayers) { livePlayers.add(p) }
                            if (muted) applyLiveMute(p, true)
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val p = param.thisObject ?: return
                            if (muted) applyLiveMute(p, true)
                        }
                    })
                } catch (_: Throwable) {}
            }
            for (m in listOf("setMuteState", "setMDefaultMute")) {
                try {
                    XposedBridge.hookAllMethods(clazz, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!muted) return
                            val args = param.args ?: return
                            if (args.isNotEmpty() && args[0] is Boolean && args[0] == false) {
                                args[0] = true
                            }
                        }
                    })
                } catch (_: Throwable) {}
            }
            XLog.i("已挂 AbsLivePlayer 直播静音钩子")
        } catch (t: Throwable) {
            XLog.e("挂载 AbsLivePlayer Hook 失败", t)
        }
    }

    private fun installAudioTrackHooks() {
        try {
            XposedBridge.hookAllConstructors(AudioTrack::class.java, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val t = param.thisObject as? AudioTrack ?: return
                    synchronized(audioTracks) { audioTracks.add(t) }
                    if (muted) applyTrackVolume(t, 0f)
                }
            })
            XposedBridge.hookAllMethods(AudioTrack::class.java, "play", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val t = param.thisObject as? AudioTrack ?: return
                    synchronized(audioTracks) { audioTracks.add(t) }
                    if (muted) applyTrackVolume(t, 0f)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val t = param.thisObject as? AudioTrack ?: return
                    if (muted) applyTrackVolume(t, 0f)
                }
            })
            for (m in listOf("setVolume", "setStereoVolume")) {
                try {
                    XposedBridge.hookAllMethods(AudioTrack::class.java, m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!muted) return
                            val args = param.args ?: return
                            for (i in args.indices) {
                                if (args[i] is Float) args[i] = 0f
                            }
                        }
                    })
                } catch (_: Throwable) {}
            }
            XLog.i("已挂 AudioTrack 静音兜底钩子")
        } catch (t: Throwable) {
            XLog.e("挂载 AudioTrack Hook 失败", t)
        }
    }

    private fun enforceMuteAll() {
        snapshot(ijkLegacyPlayers).forEach {
            applyIjkLegacyVolume(it, 0f)
            pauseIjkLegacySafely(it)
        }
        snapshot(ijkModernPlayers).forEach {
            applyIjkModernVolume(it, 0f)
            pauseIjkModernSafely(it)
        }
        snapshot(livePlayers).forEach {
            applyLiveMute(it, true)
            pauseLiveSafely(it)
        }
        snapshotTracks().forEach { applyTrackVolume(it, 0f) }
    }

    private fun restoreAll() {
        snapshot(ijkLegacyPlayers).forEach { applyIjkLegacyVolume(it, 1f) }
        snapshot(ijkModernPlayers).forEach { applyIjkModernVolume(it, 1f) }
        snapshot(livePlayers).forEach { applyLiveMute(it, false) }
        snapshotTracks().forEach { applyTrackVolume(it, 1f) }
    }

    private fun isIjkLegacyReleased(player: Any): Boolean {
        try {
            val res = XposedHelpers.callMethod(player, "isReleased")
            if (res is Boolean && res) return true
        } catch (_: Throwable) {}
        try {
            if (XposedHelpers.getBooleanField(player, "mIsRelease")) return true
        } catch (_: Throwable) {}
        return false
    }

    private fun applyIjkLegacyVolume(player: Any, vol: Float) {
        if (isIjkLegacyReleased(player)) return
        var applied = false
        try {
            XposedHelpers.callMethod(player, "setVolume", vol, vol)
            applied = true
        } catch (_: Throwable) {}
        if (!applied) {
            try { XposedHelpers.callMethod(player, "setVolume", vol) } catch (_: Throwable) {}
        }
    }

    private fun pauseIjkLegacySafely(player: Any) {
        if (isIjkLegacyReleased(player)) return
        try { XposedHelpers.callMethod(player, "pause") } catch (_: Throwable) {}
    }

    private fun isIjkModernReleased(player: Any): Boolean {
        try {
            if (XposedHelpers.getBooleanField(player, "_isReleased")) return true
        } catch (_: Throwable) {}
        try {
            val res = XposedHelpers.callMethod(player, "isReleased")
            if (res is Boolean && res) return true
        } catch (_: Throwable) {}
        return false
    }

    private fun applyIjkModernVolume(player: Any, vol: Float) {
        if (isIjkModernReleased(player)) return
        var applied = false
        try {
            XposedHelpers.callMethod(player, "setVolume", vol)
            applied = true
        } catch (_: Throwable) {}
        if (!applied) {
            try { XposedHelpers.callMethod(player, "setVolume", vol, vol) } catch (_: Throwable) {}
        }
    }

    private fun pauseIjkModernSafely(player: Any) {
        if (isIjkModernReleased(player)) return
        try { XposedHelpers.callMethod(player, "pause") } catch (_: Throwable) {}
    }

    private fun applyLiveMute(player: Any, mute: Boolean) {
        try { XposedHelpers.callMethod(player, "setMuteState", mute) } catch (_: Throwable) {}
    }

    private fun pauseLiveSafely(player: Any) {
        try { XposedHelpers.callMethod(player, "pausePlaying") } catch (_: Throwable) {}
    }

    private fun applyTrackVolume(track: AudioTrack, vol: Float) {
        try {
            if (track.state != AudioTrack.STATE_UNINITIALIZED) {
                var ok = false
                try {
                    XposedHelpers.callMethod(track, "setVolume", vol)
                    ok = true
                } catch (_: Throwable) {}
                if (!ok) {
                    try { XposedHelpers.callMethod(track, "setStereoVolume", vol, vol) } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    private fun snapshot(set: MutableSet<Any>): List<Any> = try {
        synchronized(set) { set.toList() }
    } catch (_: Throwable) {
        emptyList()
    }

    private fun snapshotTracks(): List<AudioTrack> = try {
        synchronized(audioTracks) { audioTracks.toList() }
    } catch (_: Throwable) {
        emptyList()
    }

    companion object {
        private const val ENFORCE_THROTTLE_MS = 600L
    }
}
