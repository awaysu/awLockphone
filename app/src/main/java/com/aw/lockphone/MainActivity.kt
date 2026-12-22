package com.aw.lockphone

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** 家長設定頁。 */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var a11yButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        fun text(s: String, size: Float = 16f, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, pad / 2, 0, pad / 2)
        }.also { col.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

        text("寶寶鎖屏", 28f, bold = true)
        status = text("", 16f, bold = true)

        a11yButton = Button(this).apply {
            text = "開啟無障礙設定"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        col.addView(a11yButton)

        val sw = Switch(this).apply {
            text = "手機鎖定時自動打開寶寶遊戲"
            textSize = 16f
            isChecked = Prefs.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setEnabled(this@MainActivity, on) }
            setPadding(0, pad, 0, pad)
        }
        col.addView(sw)

        col.addView(Button(this).apply {
            text = "試玩一下"
            setOnClickListener { startActivity(Intent(this@MainActivity, GameActivity::class.java)) }
        })

        text(
            """
            怎麼運作
            • 手機鎖定時，螢幕一亮就會出現寶寶遊戲，不用解鎖。
            • 遊戲裡：手指滑過有星星和音樂、點一下跳出動物、點泡泡會破、最上方的手電筒按鈕連按 5 下會亮（最小亮度），亮 10 秒後自動關。
            • 鎖定時如果快速設定被拉下來，會立刻收回去。
            • 小孩把遊戲關掉的話，1 秒內會自動再蓋回來。

            大人怎麼解鎖
            • 右下角按住 3 秒：跳出系統解鎖畫面，人臉辨識自動開始。
            • 左下角按住 3 秒：跳出輸入密碼的畫面。
            • 中下方的指紋圖示按住約 0.6 秒：跳出指紋解鎖，手指放著就能解。
            • 解鎖畫面 20 秒內沒解開會自動關掉，回到遊戲。
            • 連按兩下電源鍵：直接打開相機（不用密碼），關掉相機會回到遊戲。

            解鎖之後，這個 App 完全不會干涉手機。
            """.trimIndent(), 15f
        ).setTextColor(Color.DKGRAY)

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val on = serviceEnabled()
        status.text = if (on) "✅ 守門員已啟用" else "⚠️ 守門員還沒啟用：請到無障礙設定 → 已下載的應用程式 → 寶寶鎖屏守門員，打開它"
        status.setTextColor(if (on) Color.rgb(0, 130, 60) else Color.rgb(200, 80, 0))
        a11yButton.text = if (on) "無障礙設定" else "開啟無障礙設定"
    }

    private fun serviceEnabled(): Boolean {
        val me = ComponentName(this, GuardService::class.java).flattenToString()
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.equals(me, ignoreCase = true) }
    }
}
