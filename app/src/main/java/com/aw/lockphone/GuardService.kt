package com.aw.lockphone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.provider.MediaStore
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.util.Log

/**
 * 只在「手機鎖定中」做事：
 *  1. 螢幕一亮就把寶寶遊戲蓋在鎖定畫面上。
 *  2. 偵測到快速設定 / 通知欄被拉下來，立刻收回去。
 *  3. 連按兩下電源鍵叫出的相機不擋（系統的鎖定相機本來就不用密碼）。
 * 解鎖之後完全不干涉。
 */
class GuardService : AccessibilityService() {

    companion object {
        private const val SYSTEMUI = "com.android.systemui"

        /** 螢幕亮起後多久蓋上遊戲。 */
        private const val FACE_WAIT_MS = 250L

        /** 快速設定面板裡會出現的元件 id（Pixel / Android 16+ 的 System UI）。 */
        private val SHADE_IDS = setOf(
            "quick_settings_panel", "qs_tile_icon", "qs_tile_large", "qs_tile_small",
            "qs_tile_toggle_target", "tile_expandable", "brightness_slider",
            "shade_header_root", "expanded_qs_scroll_view", "qs_footer_actions",
        ).map { "$SYSTEMUI:id/$it" }.toSet()

        @Volatile
        var instance: GuardService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private val launchAfterFace = Runnable { launchGameIfNeeded() }
    private lateinit var keyguard: KeyguardManager
    private lateinit var power: PowerManager
    private lateinit var audio: AudioManager

    private var lastScan = 0L

    /** 相機 App 的套件名稱、最後一次看到相機畫面的時間、相機是否在最上層。 */
    private var cameraPkgs = emptySet<String>()
    private var cameraSeenAt = 0L
    private var cameraOnTop = false
    private var screenOnAt = 0L
    private val scanRunnable = Runnable { scanAndCollapse() }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                screenOnAt = SystemClock.uptimeMillis()
                handler.removeCallbacks(launchAfterFace)
                handler.postDelayed(launchAfterFace, FACE_WAIT_MS)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        keyguard = getSystemService(KeyguardManager::class.java)
        power = getSystemService(PowerManager::class.java)
        audio = getSystemService(AudioManager::class.java)
        cameraPkgs = listOf(
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA,
        ).flatMap { packageManager.queryIntentActivities(Intent(it), 0) }
            .map { it.activityInfo.packageName }.toSet()
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON), RECEIVER_NOT_EXPORTED)
        instance = this
    }

    override fun onDestroy() {
        instance = null
        runCatching { unregisterReceiver(screenReceiver) }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /**
     * 鎖著、而且還沒通過驗證才作用。
     * 人臉辨識通過但還停在鎖定畫面（要再滑一下）時，isDeviceLocked 已經是 false，守門員就不管了。
     */
    private fun active(): Boolean =
        Prefs.isEnabled(this) && keyguard.isKeyguardLocked && keyguard.isDeviceLocked

    /** 有來電、通話中、螢幕關著時都不要蓋上遊戲。 */
    private fun okToCover(): Boolean =
        active() && power.isInteractive && audio.mode == AudioManager.MODE_NORMAL

    fun launchGameIfNeeded() {
        if (!okToCover() || GameActivity.isVisible || cameraInFront()) return
        startActivity(
            Intent(this, GameActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(GameActivity.EXTRA_FROM_LOCK, true)
        )
    }

    /** 鎖定相機正在畫面上（或剛剛才出現）。 */
    private fun cameraInFront(): Boolean {
        if (SystemClock.uptimeMillis() - cameraSeenAt < 1500) return true
        return rootInActiveWindow?.packageName?.toString() in cameraPkgs
    }

    /**
     * 遊戲被小孩用手勢關掉（例如從底部往上滑）後呼叫：
     * 過一下子，如果最上層還是系統鎖定畫面，就把遊戲再蓋回去。
     * 如果是相機、來電畫面等其他 App 在最上層，就不打擾。
     */
    fun relaunchSoon(delayMs: Long = 600) {
        handler.postDelayed({
            if (!okToCover() || GameActivity.isVisible) return@postDelayed
            val top = rootInActiveWindow?.packageName?.toString()
            if (top == null || top == SYSTEMUI) launchGameIfNeeded()
        }, delayMs)
    }

    /** 系統解鎖畫面（指紋）出現後，點一下上方空白處 → 切到輸入密碼畫面。 */
    fun tapToShowPin() {
        // 已經解鎖了（例如人臉先通過）就不要點，免得點到主畫面上的東西
        if (!keyguard.isKeyguardLocked || !keyguard.isDeviceLocked) return
        if (rootInActiveWindow?.packageName?.toString() != SYSTEMUI) return
        tapAt(0.3f)
    }

    /** 解鎖畫面開太久沒解開（多半是小孩誤觸）→ 按返回把它關掉。 */
    fun closeBouncer(step: Int = 0) {
        // 指紋式解鎖畫面按返回關不掉 → 先點一次空白處轉成密碼畫面，
        // 之後只按返回（第一次可能只收起鍵盤），直到遊戲回到最上層。
        if (step > 5 || !active() || GameActivity.hasFocus) return
        if (step == 0) tapAt(0.3f) else performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({ closeBouncer(step + 1) }, 500)
    }

    private fun tapAt(yFraction: Float) {
        val dm = resources.displayMetrics
        val path = Path().apply { moveTo(dm.widthPixels / 2f, dm.heightPixels * yFraction) }
        dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
                .build(),
            null, null
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) trackCamera(event)
        if (cameraOnTop && event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            handler.removeCallbacks(cameraGoneCheck)
            handler.removeCallbacks(cameraGoneRetry)
            handler.postDelayed(cameraGoneCheck, 300)
        }
        if (event.packageName?.toString() != SYSTEMUI && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        if (!active()) return
        // 內容變化事件很密集，節流一下
        val now = SystemClock.uptimeMillis()
        handler.removeCallbacks(scanRunnable)
        if (now - lastScan > 120) scanAndCollapse() else handler.postDelayed(scanRunnable, 120)
    }

    /**
     * 連按兩下電源鍵 → 系統開啟鎖定相機。
     * 遊戲如果剛好在相機之後才蓋上來，就讓開；相機關掉回到鎖定畫面時再把遊戲蓋回來。
     */
    private fun trackCamera(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        val now = SystemClock.uptimeMillis()
        when {
            pkg in cameraPkgs -> {
                cameraSeenAt = now
                cameraOnTop = true
                if (GameActivity.isVisible && now - screenOnAt < 3000) {
                    Log.d("Guard", "camera launched -> game steps aside")
                    GameActivity.stepAside()
                }
            }
            pkg == packageName -> {}   // 遊戲自己讓開時也會發事件，不算相機關掉
            pkg == SYSTEMUI -> if (cameraOnTop) cameraGoneCheck.run()
            else -> if (cameraOnTop) {
                Log.d("Guard", "other window $pkg while camera")
                cameraGoneCheck.run()
            }
        }
    }

    private val cameraGoneRetry: Runnable = Runnable { cameraGoneCheck.run() }

    /** 相機視窗不見了（被關掉）→ 回到鎖定畫面，把遊戲蓋回來。 */
    private val cameraGoneCheck: Runnable = Runnable {
        if (!cameraOnTop) return@Runnable
        val cameraShown = windows.any { w ->
            w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                w.root?.packageName?.toString() in cameraPkgs
        }
        if (cameraShown) {
            // 關閉動畫期間視窗還在，過一下再看（相機開著時每 0.5 秒看一次，很省電）
            if (power.isInteractive) handler.postDelayed(cameraGoneRetry, 500)
            return@Runnable
        }
        Log.d("Guard", "camera closed -> game back")
        cameraOnTop = false
        cameraSeenAt = 0L
        // 畫面切換有時比較慢，多試幾次（遊戲已經在畫面上就不會重複開）
        relaunchSoon(300); relaunchSoon(1000); relaunchSoon(2000)
    }

    private var attempt = 0
    private val recheck = Runnable { scanAndCollapse() }

    private fun shadeOpen(): Boolean = windows.any { w ->
        val root = w.root ?: return@any false
        root.packageName?.toString() == SYSTEMUI && containsShade(root, 0)
    }

    private fun scanAndCollapse() {
        lastScan = SystemClock.uptimeMillis()
        handler.removeCallbacks(recheck)
        if (!active() || !shadeOpen()) { attempt = 0; return }

        // Android 17 的 Pixel 上「收合通知欄」指令無效、模擬滑動也無效，
        // 只有回主畫面能確實把面板關掉（鎖定中按 Home = 回到鎖定畫面），遊戲隨後會再蓋回來。
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        performGlobalAction(GLOBAL_ACTION_HOME)
        Log.d("Guard", "shade open -> home (attempt $attempt)")
        attempt++
        handler.postDelayed(recheck, 300)
        relaunchSoon(500)
    }

    private fun containsShade(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 40) return false
        if (node.viewIdResourceName in SHADE_IDS && node.isVisibleToUser) return true
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            if (containsShade(c, depth + 1)) return true
        }
        return false
    }

    override fun onInterrupt() {}
}
