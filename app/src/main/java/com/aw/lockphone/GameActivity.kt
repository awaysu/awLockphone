package com.aw.lockphone

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.window.OnBackInvokedDispatcher

/** 蓋在鎖定畫面上的寶寶遊戲。 */
class GameActivity : Activity() {

    companion object {
        const val EXTRA_FROM_LOCK = "from_lock"
        private const val TORCH_MS = 10_000L
        private const val BOUNCER_TIMEOUT_MS = 20_000L

        @Volatile
        var isVisible = false
            private set

        /** 遊戲畫面目前是不是在最上層（沒被解鎖畫面蓋住）。 */
        @Volatile
        var hasFocus = false
            private set

        @Volatile
        private var current: GameActivity? = null

        /** 相機（連按兩下電源）出來了 → 遊戲讓開，不要蓋住相機。 */
        fun stepAside() {
            val a = current ?: return
            a.runOnUiThread { if (!a.isFinishing) a.leave() }
        }
    }

    private lateinit var view: GameView
    private lateinit var camera: CameraManager
    private var torchId: String? = null
    private var torchMaxLevel = 1
    private var torchOn = false
    private var fromLock = false
    private var exiting = false
    private val handler = Handler(Looper.getMainLooper())
    private val torchOff = Runnable { setTorch(false) }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) { torchOn = enabled; view.torchOn = enabled }
        }
    }

    /** 大人解鎖了 → 遊戲退場。 */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (fromLock) leave()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        setShowWhenLocked(true)
        fromLock = intent.getBooleanExtra(EXTRA_FROM_LOCK, false)

        camera = getSystemService(CameraManager::class.java)
        torchId = runCatching {
            camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
        torchMaxLevel = torchId?.let {
            runCatching {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL)
            }.getOrNull()
        } ?: 1
        camera.registerTorchCallback(torchCallback, handler)

        view = GameView(this, onTorch = ::toggleTorch, onFace = { unlock(pin = false) }, onPin = { unlock(pin = true) })
        setContentView(view)

        // 返回鍵 / 返回手勢：什麼都不做
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY) { }

        registerReceiver(
            unlockReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
            },
            RECEIVER_NOT_EXPORTED
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromLock = intent.getBooleanExtra(EXTRA_FROM_LOCK, fromLock)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        Companion.hasFocus = hasFocus
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
    }

    override fun onStop() {
        super.onStop()
        isVisible = false
        hasFocus = false
        setTorch(false)
        val screenOn = getSystemService(android.os.PowerManager::class.java).isInteractive
        if (!screenOn) {
            // 螢幕關了 → 遊戲先收掉，下次亮起才能先讓人臉辨識跑
            leave()
            return
        }
        // 被小孩滑掉（不是大人離開）→ 請守門員等一下再蓋回來
        if (fromLock && !exiting && !isFinishing) GuardService.instance?.relaunchSoon()
    }

    override fun onDestroy() {
        if (current === this) current = null
        handler.removeCallbacksAndMessages(null)
        runCatching { camera.unregisterTorchCallback(torchCallback) }
        runCatching { unregisterReceiver(unlockReceiver) }
        setTorch(false)
        super.onDestroy()
    }

    /** 按滿 5 下 → 打開，10 秒後自動關。 */
    private fun toggleTorch() { if (!torchOn) setTorch(true) }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        handler.removeCallbacks(torchOff)
        runCatching {
            // 亮的時候用最小亮度（等級 1），不刺眼也省電；不支援調亮度的機型就一般開啟
            if (on && torchMaxLevel > 1) camera.turnOnTorchWithStrengthLevel(id, 1)
            else camera.setTorchMode(id, on)
        }.onFailure { android.util.Log.w("Game", "torch on=$on max=$torchMaxLevel failed", it) }
        torchOn = on
        if (::view.isInitialized) view.torchOn = on
        if (on) handler.postDelayed(torchOff, TORCH_MS)   // 幾秒後自動關，省電也不刺眼
    }

    /**
     * 叫出系統解鎖畫面，成功才離開遊戲。
     *  - pin = false：系統的生物辨識解鎖畫面，人臉辨識會自動開始掃，指紋也能用。
     *  - pin = true ：再替使用者點一下空白處，切到輸入密碼的畫面。
     * 如果是小孩誤觸，解鎖畫面停太久沒解開，就自動關掉回到遊戲。
     */
    private fun unlock(pin: Boolean) {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { leave(); return }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = leave()
        })
        if (pin) handler.postDelayed({ GuardService.instance?.tapToShowPin() }, 700)
        handler.removeCallbacks(bouncerTimeout)
        handler.postDelayed(bouncerTimeout, BOUNCER_TIMEOUT_MS)
    }

    private val bouncerTimeout = Runnable {
        val km = getSystemService(KeyguardManager::class.java)
        if (!exiting && km.isKeyguardLocked) GuardService.instance?.closeBouncer()
    }

    private fun leave() {
        exiting = true
        setTorch(false)
        finish()
    }
}
