package com.aw.lockphone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 給三歲小孩的畫面：沒有輸贏、沒有文字，任何動作都有聲音、顏色和震動。
 *  - 手指滑過：彩色星星軌跡 + 鐘琴音（越上面音越高）
 *  - 點一下：煙火 + 跳出一隻動物
 *  - 點泡泡：泡泡破掉
 *  - 最上方手電筒按鈕：連按 5 下真的打開（最小亮度，10 秒後自動關）
 *  - 中下方指紋圖示（對準指紋感應器）：按住 0.6 秒 → 系統指紋／人臉解鎖
 *  - 右下角按住 3 秒：人臉辨識解鎖
 *  - 左下角按住 3 秒：跳出輸入密碼
 */
@SuppressLint("ViewConstructor")
class GameView(
    context: Context,
    private val onTorch: () -> Unit,
    private val onFace: () -> Unit,
    private val onPin: () -> Unit,
) : View(context) {

    /** 大人用的「按住」區域 */
    private enum class Zone { FACE, PIN, FINGER }

    var torchOn = false
        set(v) { field = v; invalidate() }

    private val dp = resources.displayMetrics.density
    private val synth = Synth()
    private val vibrator: Vibrator =
        context.getSystemService(VibratorManager::class.java).defaultVibrator

    // ---------- 物件 ----------
    private class Particle(
        var x: Float, var y: Float, var vx: Float, var vy: Float,
        var life: Float, val maxLife: Float, val size: Float, val color: Int, val star: Boolean,
    )

    private class Popup(val emoji: String, val x: Float, val y: Float, var age: Float = 0f)

    private class Bubble(var x: Float, var y: Float, val r: Float, val color: Int, val speed: Float, val wobble: Float)

    private val particles = ArrayList<Particle>()
    private val popups = ArrayList<Popup>()
    private val bubbles = ArrayList<Bubble>()

    private val animals = listOf("🐶", "🐱", "🐰", "🐻", "🐼", "🐸", "🐥", "🦁", "🐮", "🐷", "🐵", "🦄", "🐳", "🦋", "🐞", "🐠", "🌈", "⭐")

    // ---------- 觸控狀態 ----------
    private class Finger(var x: Float, var y: Float, val downX: Float, val downY: Float, val downAt: Long) {
        var lastNoteAt = 0L
        var lastNoteX = x
        var lastNoteY = y
        var travelled = 0f
    }

    private val fingers = HashMap<Int, Finger>()
    private var exitPointer = -1
    private var exitStart = 0L
    private var exitZone = Zone.FACE
    private var lastTick = 0L

    private fun holdMs(z: Zone) = if (z == Zone.FINGER) 600L else 3000L

    // ---------- 畫筆 ----------
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4 * dp; color = Color.argb(140, 255, 255, 255)
        strokeCap = Paint.Cap.ROUND
    }
    private val starPath = Path()
    private var hue = Random.nextFloat() * 360f
    private var lastFrame = 0L

    private val torchRadius get() = 40 * dp

    // 手電筒要連續按 5 下才會亮；兩下之間隔太久就重新數
    private val torchTapsNeeded = 5
    private val torchTapGapMs = 900L
    private var torchTaps = 0
    private var lastTorchTap = 0L
    private val torchCx get() = width / 2f
    private val torchCy get() = 110 * dp
    private val exitSize get() = 90 * dp

    // Pixel 10 的螢幕下指紋感應器：(540, 1779)，半徑 100px，螢幕 1080x2424 → 換成比例
    private val fpCx get() = width * 0.5f
    private val fpCy get() = height * (1779f / 2424f)
    private val fpR get() = width * (100f / 1080f)

    private fun zoneAt(x: Float, y: Float): Zone? = when {
        hypot(x - fpCx, y - fpCy) < fpR * 1.2f -> Zone.FINGER
        y > height - exitSize && x > width - exitSize -> Zone.FACE
        y > height - exitSize && x < exitSize -> Zone.PIN
        else -> null
    }

    private fun zoneCenter(z: Zone): Pair<Float, Float> = when (z) {
        Zone.FINGER -> fpCx to fpCy
        Zone.FACE -> (width - exitSize / 2) to (height - exitSize / 2)
        Zone.PIN -> (exitSize / 2) to (height - exitSize / 2)
    }

    // ======================================================================

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        synth.release()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceAtMost(0.05f)
        lastFrame = now
        update(dt)

        drawBackground(canvas)
        drawBubbles(canvas)
        drawParticles(canvas)
        drawPopups(canvas)
        drawFingerprint(canvas)
        drawTorchButton(canvas, now)
        drawExitProgress(canvas, now)

        if (exitPointer >= 0 && now - exitStart >= holdMs(exitZone)) {
            exitPointer = -1
            if (exitZone == Zone.PIN) onPin() else onFace()   // 指紋和人臉都走系統的生物辨識解鎖
        }
        postInvalidateOnAnimation()
    }

    private fun update(dt: Float) {
        hue = (hue + dt * 12f) % 360f

        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt
            p.vy += 260 * dt * dp / 3     // 一點點重力
            p.vx *= 0.985f; p.vy *= 0.985f
        }
        popups.removeAll { it.age += dt; it.age > 1.6f }

        if (width > 0) {
            if (bubbles.size < 7 && Random.nextFloat() < dt * 1.2f) spawnBubble()
            val t = SystemClock.uptimeMillis() / 1000f
            bubbles.removeAll { b ->
                b.y -= b.speed * dt
                b.x += sin(t * 1.5f + b.wobble) * 20 * dt * dp
                b.y < -b.r
            }
        }
    }

    private fun spawnBubble() {
        val r = (34 + Random.nextFloat() * 30) * dp
        bubbles += Bubble(
            x = r + Random.nextFloat() * (width - 2 * r),
            y = height + r,
            r = r,
            color = Color.HSVToColor(floatArrayOf(Random.nextFloat() * 360, 0.45f, 1f)),
            speed = (40 + Random.nextFloat() * 50) * dp,
            wobble = Random.nextFloat() * 6f,
        )
    }

    // ---------- 繪圖 ----------

    private fun drawBackground(c: Canvas) {
        val top: Int
        val bottom: Int
        if (torchOn) {
            top = Color.rgb(255, 250, 215); bottom = Color.rgb(255, 214, 120)
        } else {
            top = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.35f))
            bottom = Color.HSVToColor(floatArrayOf((hue + 60) % 360, 0.65f, 0.55f))
        }
        paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    private fun drawBubbles(c: Canvas) {
        for (b in bubbles) {
            paint.shader = RadialGradient(
                b.x - b.r * 0.35f, b.y - b.r * 0.35f, b.r * 1.3f,
                Color.argb(230, 255, 255, 255), b.color, Shader.TileMode.CLAMP
            )
            paint.alpha = 200
            c.drawCircle(b.x, b.y, b.r, paint)
        }
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawParticles(c: Canvas) {
        for (p in particles) {
            val a = (p.life / p.maxLife).coerceIn(0f, 1f)
            paint.color = p.color
            paint.alpha = (a * 255).toInt()
            val s = p.size * (0.5f + 0.5f * a)
            if (p.star) drawStar(c, p.x, p.y, s) else c.drawCircle(p.x, p.y, s, paint)
        }
        paint.alpha = 255
    }

    private fun drawStar(c: Canvas, x: Float, y: Float, r: Float) {
        starPath.reset()
        for (i in 0 until 10) {
            val rr = if (i % 2 == 0) r else r * 0.45f
            val ang = Math.PI / 5 * i - Math.PI / 2
            val px = x + (rr * cos(ang)).toFloat()
            val py = y + (rr * sin(ang)).toFloat()
            if (i == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
        c.drawPath(starPath, paint)
    }

    private fun drawPopups(c: Canvas) {
        for (p in popups) {
            val grow = min(1f, p.age / 0.25f)
            val bounce = 1f + 0.15f * sin(p.age * 12f) * (1 - min(1f, p.age / 0.8f))
            val fade = if (p.age > 1.1f) 1f - (p.age - 1.1f) / 0.5f else 1f
            emojiPaint.textSize = 110 * dp * grow * bounce
            emojiPaint.alpha = (fade.coerceIn(0f, 1f) * 255).toInt()
            c.drawText(p.emoji, p.x, p.y - p.age * 40 * dp + emojiPaint.textSize / 3, emojiPaint)
        }
    }

    private fun drawTorchButton(c: Canvas, now: Long) {
        val pulse = 1f + 0.05f * sin(now / 300f)
        val r = torchRadius * pulse
        if (torchOn) {
            paint.shader = RadialGradient(torchCx, torchCy, r * 3, Color.argb(200, 255, 255, 200), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(torchCx, torchCy, r * 3, paint)
            paint.shader = null
        }
        paint.color = if (torchOn) Color.rgb(255, 200, 40) else Color.rgb(255, 255, 255)
        paint.alpha = if (torchOn) 255 else 210
        c.drawCircle(torchCx, torchCy, r, paint)
        paint.alpha = 255
        emojiPaint.alpha = 255
        emojiPaint.textSize = 40 * dp
        c.drawText(if (torchOn) "☀️" else "🔦", torchCx, torchCy + 14 * dp, emojiPaint)

        // 按了幾下：按鈕上方一排小圓點
        if (torchTaps > 0 && now - lastTorchTap <= torchTapGapMs) {
            val gap = 14 * dp
            val startX = torchCx - gap * (torchTapsNeeded - 1) / 2
            for (k in 0 until torchTapsNeeded) {
                paint.color = Color.WHITE
                paint.alpha = if (k < torchTaps) 255 else 70
                c.drawCircle(startX + k * gap, torchCy - r - 16 * dp, 4 * dp, paint)
            }
            paint.alpha = 255
        }
    }

    /** 畫一個指紋圖示，位置對準手機的指紋感應器。 */
    private fun drawFingerprint(c: Canvas) {
        paint.color = Color.argb(70, 255, 255, 255)
        c.drawCircle(fpCx, fpCy, fpR, paint)
        val stroke = Paint(ringPaint).apply { color = Color.argb(190, 255, 255, 255); strokeWidth = 3 * dp }
        for (k in 1..4) {
            val rr = fpR * 0.18f * k
            c.drawArc(RectF(fpCx - rr, fpCy - rr * 1.15f, fpCx + rr, fpCy + rr * 1.15f), 200f, 140f + k * 10, false, stroke)
            c.drawArc(RectF(fpCx - rr, fpCy - rr * 1.15f, fpCx + rr, fpCy + rr * 1.15f), 20f, 120f - k * 8, false, stroke)
        }
        paint.color = Color.WHITE
    }

    private fun drawExitProgress(c: Canvas, now: Long) {
        if (exitPointer < 0) return
        val held = now - exitStart
        val total = holdMs(exitZone)
        val hidden = if (exitZone == Zone.FINGER) 0L else 600L  // 角落不到 0.6 秒不顯示，小孩亂摸看不出那裡有東西
        if (held < hidden) return
        val f = ((held - hidden).toFloat() / (total - hidden)).coerceIn(0f, 1f)
        val (cx, cy) = zoneCenter(exitZone)
        val rad = if (exitZone == Zone.FINGER) fpR + 8 * dp else 26 * dp
        c.drawArc(RectF(cx - rad, cy - rad, cx + rad, cy + rad), -90f, 360f * f, false, ringPaint)
    }

    // ---------- 觸控 ----------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val x = e.getX(i); val y = e.getY(i)
                when {
                    hypot(x - torchCx, y - torchCy) < torchRadius * 1.15f -> {
                        if (torchOn) {
                            // 亮著的時候按它不會關燈（10 秒後自動關），只給一點反應
                            torchTaps = 0
                            synth.pop()
                            sparkle(torchCx, torchCy, 8)
                            vibrate(VibrationEffect.EFFECT_TICK)
                        } else {
                            if (now - lastTorchTap > torchTapGapMs) torchTaps = 0
                            lastTorchTap = now
                            torchTaps++
                            if (torchTaps >= torchTapsNeeded) {
                                torchTaps = 0
                                onTorch()
                                synth.pop()
                                burst(torchCx, torchCy, 30, star = true)
                                vibrate(VibrationEffect.EFFECT_HEAVY_CLICK)
                            } else {
                                // 每按一下都有小反應：音一次比一次高
                                synth.note(torchTaps * 2)
                                sparkle(torchCx, torchCy, 6)
                                vibrate(VibrationEffect.EFFECT_TICK)
                            }
                        }
                    }
                    zoneAt(x, y) != null && e.pointerCount == 1 -> {
                        exitPointer = id; exitStart = now; exitZone = zoneAt(x, y)!!
                        fingers[id] = Finger(x, y, x, y, now)
                    }
                    else -> {
                        fingers[id] = Finger(x, y, x, y, now)
                        sparkle(x, y, 6)
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val id = e.getPointerId(i)
                    val f = fingers[id] ?: continue
                    val x = e.getX(i); val y = e.getY(i)
                    val d = hypot(x - f.x, y - f.y)
                    if (id == exitPointer) {
                        if (hypot(x - f.downX, y - f.downY) > 40 * dp) exitPointer = -1
                        else continue
                    }
                    if (d < 2) continue
                    // 沿著手指路徑撒星星
                    val steps = (d / (10 * dp)).toInt().coerceIn(1, 6)
                    for (s in 1..steps) {
                        val t = s / steps.toFloat()
                        sparkle(f.x + (x - f.x) * t, f.y + (y - f.y) * t, 1)
                    }
                    f.travelled += d
                    f.x = x; f.y = y
                    val noteDist = hypot(x - f.lastNoteX, y - f.lastNoteY)
                    if (now - f.lastNoteAt > 110 && noteDist > 28 * dp) {
                        f.lastNoteAt = now; f.lastNoteX = x; f.lastNoteY = y
                        val idx = ((1 - y / height) * synth.noteCount).toInt()
                        synth.note(idx)
                        if (now - lastTick > 90) { lastTick = now; vibrate(VibrationEffect.EFFECT_TICK) }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                if (id == exitPointer) exitPointer = -1
                val f = fingers.remove(id)
                if (f != null && now - f.downAt < 350 && f.travelled < 30 * dp) tap(f.downX, f.downY)
            }

            MotionEvent.ACTION_CANCEL -> {
                fingers.clear(); exitPointer = -1
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        val hit = bubbles.firstOrNull { hypot(it.x - x, it.y - y) < it.r * 1.2f }
        if (hit != null) {
            bubbles.remove(hit)
            synth.pop()
            burst(hit.x, hit.y, 24, star = false, baseColor = hit.color)
            vibrate(VibrationEffect.EFFECT_CLICK)
            return
        }
        burst(x, y, 36, star = true)
        popups += Popup(animals.random(), x, y)
        synth.note(Random.nextInt(synth.noteCount))
        postDelayed({ synth.note(Random.nextInt(synth.noteCount)) }, 120)
        vibrate(VibrationEffect.EFFECT_CLICK)
        if (popups.size > 6) popups.removeAt(0)
    }

    private fun sparkle(x: Float, y: Float, n: Int) {
        repeat(n) {
            val a = Random.nextFloat() * 6.283f
            val sp = Random.nextFloat() * 60 * dp
            particles += Particle(
                x, y, cos(a) * sp, sin(a) * sp - 30 * dp,
                life = 0.9f, maxLife = 0.9f,
                size = (6 + Random.nextFloat() * 10) * dp,
                color = Color.HSVToColor(floatArrayOf((hue + Random.nextFloat() * 120) % 360, 0.8f, 1f)),
                star = Random.nextBoolean(),
            )
        }
        trim()
    }

    private fun burst(x: Float, y: Float, n: Int, star: Boolean, baseColor: Int? = null) {
        repeat(n) {
            val a = Random.nextFloat() * 6.283f
            val sp = (120 + Random.nextFloat() * 260) * dp
            particles += Particle(
                x, y, cos(a) * sp, sin(a) * sp,
                life = 1.2f, maxLife = 1.2f,
                size = (8 + Random.nextFloat() * 12) * dp,
                color = baseColor ?: Color.HSVToColor(floatArrayOf(Random.nextFloat() * 360, 0.85f, 1f)),
                star = star,
            )
        }
        trim()
    }

    private fun trim() {
        if (particles.size > 600) particles.subList(0, particles.size - 600).clear()
    }

    private fun vibrate(effect: Int) {
        runCatching { vibrator.vibrate(VibrationEffect.createPredefined(effect)) }
    }
}
