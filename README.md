# awLockphone 寶寶鎖屏

給小小孩玩的 Android 鎖屏遊戲。三歲小孩拿到手機，常常只是想學大人滑手機，一有反應就很開心；但他會從頂端往下拉出快速設定，亂點 Wi‑Fi、藍牙、自動旋轉、手電筒。

awLockphone 在手機**鎖定時**蓋上一個彩色的觸控遊戲，讓他滑得開心，又碰不到系統設定。解鎖之後完全不干涉手機。

| 滑一滑、點一點 | 手電筒要連按 5 下 | 手電筒亮了 |
|:---:|:---:|:---:|
| ![遊戲畫面](screenshots/01-play.png) | ![手電筒計數](screenshots/02-torch-count.png) | ![手電筒亮起](screenshots/03-torch-on.png) |

## 給小孩的遊戲

沒有輸贏、沒有文字，每個動作都有聲音、顏色和震動：

- **手指滑過**：留下彩色星星，伴隨鐘琴音（越往上音越高，五聲音階怎麼按都好聽）
- **點一下**：放煙火，跳出一隻動物
- **點泡泡**：泡泡「啵」一聲破掉
- **最上方的手電筒**：連按 5 下才會亮（避免一直開關），用**最小亮度**，10 秒後自動關

## 擋住快速設定

- 手機鎖定時，螢幕一亮就自動出現遊戲（不用解鎖）
- 鎖定時快速設定／通知欄被拉下來，會立刻收回去
- 小孩用手勢把遊戲關掉，1 秒內會自動蓋回來
- 有來電或通話中不會蓋上遊戲
- **連按兩下電源鍵 → 直接打開相機，不用密碼**（系統的鎖定相機，只能拍照、看剛拍的照片），遊戲會讓開；關掉相機就回到遊戲

## 大人怎麼解鎖

| 動作 | 結果 |
|---|---|
| 右下角按住 3 秒 | 跳出系統解鎖畫面，人臉辨識自動開始 |
| 左下角按住 3 秒 | 跳出輸入密碼的畫面 |
| 中下方指紋圖示按住約 0.6 秒 | 跳出系統指紋解鎖（圖示對準手機的指紋感應器） |

解鎖畫面 20 秒內沒解開會自動關掉、回到遊戲，小孩誤觸也不會一直停在解鎖畫面。

## 安裝

1. 安裝 APK（[Releases](../../releases) 或 [awaysu.cc/software](https://www.awaysu.cc/software/awlockphone)）
2. 打開「寶寶鎖屏」App，按「開啟無障礙設定」
3. 到 **無障礙 → 已下載的應用程式 → 寶寶鎖屏守門員**，把它打開

也可以用 adb 直接啟用：

```sh
adb shell settings put secure enabled_accessibility_services com.aw.lockphone/com.aw.lockphone.GuardService
```

App 裡有開關可以暫時關掉「鎖定時自動打開遊戲」。

## 運作原理

- `GameActivity`：`showWhenLocked` 的全螢幕 Activity，蓋在鎖定畫面上；沉浸模式隱藏系統列，返回手勢不作用。
- `GameView`：Canvas 自繪的遊戲畫面；音效用 `AudioTrack` 即時合成，不需要音效檔。
- `GuardService`：無障礙服務，只在「鎖定且尚未驗證」時作用：
  - 收到 `SCREEN_ON` 就啟動遊戲（無障礙服務可以從背景開 Activity）。
  - 從視窗樹偵測 System UI 的快速設定元件（`quick_settings_panel`、`qs_tile_*` …），出現就執行 `GLOBAL_ACTION_HOME` 收回，再把遊戲蓋回來。
- 解鎖用 `KeyguardManager.requestDismissKeyguard()` 叫出系統自己的解鎖畫面，App 不會接觸到密碼或生物辨識資料。

## 已知限制

- 在 **Pixel 10 / Android 17** 上開發與實測。其他廠牌的 System UI 元件名稱不同，快速設定偵測可能要調整。
- Android 17 上「收合通知欄」的無障礙指令無效，所以改用「回主畫面」收回；面板會先閃一下才被收掉。
- 遊戲蓋住鎖定畫面時，系統不會自動做人臉辨識或監聽指紋，要用上面的三種方式叫出解鎖畫面。
- 中下方指紋圖示的位置是依 Pixel 10 的感應器座標換算的。

## 建置

需要 Android Studio（或 JDK 17+ 與 Android SDK 36）：

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

minSdk 33（Android 13），targetSdk 36。

## 授權

MIT License
