package com.oyun.gokyuzupilotu

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.random.Random

/**
 * Gökyüzü Pilotu – dokununca yükselen uçak.
 * Engeller: aşağıda düz (tek) binalar, yukarıda fırtına bulutları.
 */
class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {

    private enum class State { READY, PLAYING, OVER }

    private class Obstacle(var x: Float, val gapCenter: Float, val color: Int, val windowSeed: Int) {
        var scored = false
    }

    private var thread: Thread? = null
    @Volatile private var running = false
    private var surfaceReady = false

    private var state = State.READY
    private var w = 0f
    private var h = 0f
    private var u = 1f // ekran ölçeği birimi

    // Uçak
    private var planeX = 0f
    private var planeY = 0f
    private var velocity = 0f
    private val planeW get() = 34f * u
    private val planeH get() = 14f * u

    // Fizik (ölçek birimiyle çarpılır)
    private val gravity get() = 0.55f * u
    private val flapPower get() = -9.5f * u
    private val speed get() = 3.2f * u

    private val obstacles = mutableListOf<Obstacle>()
    private val obstacleW get() = 70f * u
    private val gapSize get() = 170f * u
    private val spacing get() = 220f * u

    private var groundOffset = 0f
    private var clouds = mutableListOf<FloatArray>() // arka plan bulutları: x, y, ölçek

    private var score = 0
    private var best = 0
    private val prefs = context.getSharedPreferences("oyun", Context.MODE_PRIVATE)

    private val buildingColors = intArrayOf(
        Color.rgb(231, 111, 81), Color.rgb(42, 157, 143), Color.rgb(233, 196, 106),
        Color.rgb(106, 76, 147), Color.rgb(69, 123, 157), Color.rgb(244, 162, 97)
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        setShadowLayer(6f, 0f, 3f, Color.argb(140, 0, 0, 0))
    }
    private var skyShader: Shader? = null

    init {
        holder.addCallback(this)
        best = prefs.getInt("best", 0)
    }

    // ---------- Yaşam döngüsü ----------

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        start()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        w = width.toFloat()
        h = height.toFloat()
        u = w / 400f
        skyShader = LinearGradient(0f, 0f, 0f, h,
            Color.rgb(80, 160, 230), Color.rgb(190, 230, 255), Shader.TileMode.CLAMP)
        clouds = MutableList(5) {
            floatArrayOf(Random.nextFloat() * w, Random.nextFloat() * h * 0.5f, 0.6f + Random.nextFloat() * 0.8f)
        }
        reset()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stop()
    }

    fun resume() { if (surfaceReady) start() }
    fun pause() { stop() }

    private fun start() {
        if (running) return
        running = true
        thread = Thread(this).also { it.start() }
    }

    private fun stop() {
        running = false
        try { thread?.join(500) } catch (_: InterruptedException) {}
        thread = null
    }

    // ---------- Oyun döngüsü ----------

    override fun run() {
        val frameMs = 1000L / 60
        while (running) {
            val t0 = System.currentTimeMillis()
            if (w > 0) {
                update()
                val c = holder.lockCanvas()
                if (c != null) {
                    try { render(c) } finally { holder.unlockCanvasAndPost(c) }
                }
            }
            val dt = System.currentTimeMillis() - t0
            if (dt < frameMs) Thread.sleep(frameMs - dt)
        }
    }

    private fun groundY() = h - 60f * u

    private fun reset() {
        planeX = w * 0.25f
        planeY = h * 0.45f
        velocity = 0f
        score = 0
        obstacles.clear()
        var x = w + 100f * u
        repeat(4) {
            obstacles.add(newObstacle(x))
            x += spacing + obstacleW
        }
        state = State.READY
    }

    private fun newObstacle(x: Float): Obstacle {
        val minC = 120f * u + gapSize / 2
        val maxC = groundY() - 80f * u - gapSize / 2
        val center = minC + Random.nextFloat() * (maxC - minC).coerceAtLeast(1f)
        return Obstacle(x, center, buildingColors.random(), Random.nextInt())
    }

    private fun update() {
        // Arka plan bulutları her durumda kayar
        for (c in clouds) {
            c[0] -= 0.4f * u * c[2]
            if (c[0] < -120f * u) { c[0] = w + 60f * u; c[1] = Random.nextFloat() * h * 0.5f }
        }

        when (state) {
            State.READY -> {
                planeY = h * 0.45f + kotlin.math.sin(System.currentTimeMillis() / 250.0).toFloat() * 8f * u
                groundOffset = (groundOffset + speed) % (40f * u)
            }
            State.PLAYING -> {
                velocity += gravity
                planeY += velocity
                groundOffset = (groundOffset + speed) % (40f * u)

                for (o in obstacles) o.x -= speed
                if (obstacles.first().x + obstacleW < 0) {
                    obstacles.removeAt(0)
                    obstacles.add(newObstacle(obstacles.last().x + spacing + obstacleW))
                }

                for (o in obstacles) {
                    if (!o.scored && o.x + obstacleW < planeX - planeW / 2) {
                        o.scored = true
                        score++
                    }
                }

                if (collides()) gameOver()
            }
            State.OVER -> {
                if (planeY < groundY() - planeH / 2) {
                    velocity += gravity
                    planeY = (planeY + velocity).coerceAtMost(groundY() - planeH / 2)
                }
            }
        }
    }

    private fun collides(): Boolean {
        val m = 4f * u // biraz affedici çarpışma kutusu
        val left = planeX - planeW / 2 + m
        val right = planeX + planeW / 2 - m
        val top = planeY - planeH / 2 + m
        val bottom = planeY + planeH / 2 - m

        if (bottom >= groundY() || top <= 0f) return true
        for (o in obstacles) {
            if (right > o.x && left < o.x + obstacleW) {
                if (top < o.gapCenter - gapSize / 2 || bottom > o.gapCenter + gapSize / 2) return true
            }
        }
        return false
    }

    private fun gameOver() {
        state = State.OVER
        if (score > best) {
            best = score
            prefs.edit().putInt("best", best).apply()
        }
    }

    // ---------- Dokunma ----------

    private var overTime = 0L

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            when (state) {
                State.READY -> { state = State.PLAYING; velocity = flapPower }
                State.PLAYING -> velocity = flapPower
                State.OVER -> {
                    if (overTime == 0L) overTime = System.currentTimeMillis()
                    // Yanlışlıkla hemen yeniden başlamayı önle
                    if (System.currentTimeMillis() - overTime > 600 || planeY >= groundY() - planeH / 2 - 1) {
                        overTime = 0L
                        reset()
                    }
                }
            }
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    // ---------- Çizim ----------

    private fun render(canvas: Canvas) {
        paint.shader = skyShader
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        for (c in clouds) drawSoftCloud(canvas, c[0], c[1], c[2])
        for (o in obstacles) drawObstacle(canvas, o)
        drawGround(canvas)
        drawPlane(canvas)
        drawHud(canvas)
    }

    private fun drawSoftCloud(canvas: Canvas, x: Float, y: Float, s: Float) {
        paint.color = Color.argb(200, 255, 255, 255)
        val r = 22f * u * s
        canvas.drawCircle(x, y, r, paint)
        canvas.drawCircle(x + r, y - r * 0.4f, r * 1.2f, paint)
        canvas.drawCircle(x + r * 2.2f, y, r, paint)
        canvas.drawRect(x, y, x + r * 2.2f, y + r, paint)
    }

    private fun drawObstacle(canvas: Canvas, o: Obstacle) {
        val gapTop = o.gapCenter - gapSize / 2
        val gapBottom = o.gapCenter + gapSize / 2
        val x = o.x
        val bw = obstacleW

        // --- Üst: fırtına bulutu ---
        paint.color = Color.rgb(85, 92, 110)
        canvas.drawRect(x - 6f * u, 0f, x + bw + 6f * u, gapTop - 14f * u, paint)
        val r = 18f * u
        var cx = x - 2f * u
        while (cx <= x + bw + 2f * u) {
            canvas.drawCircle(cx, gapTop - 16f * u, r, paint)
            cx += bw / 3f
        }
        // şimşek
        paint.color = Color.rgb(255, 214, 10)
        val bolt = Path().apply {
            val bx = x + bw * 0.5f
            val by = gapTop - 40f * u
            moveTo(bx, by)
            lineTo(bx - 8f * u, by + 16f * u)
            lineTo(bx - 1f * u, by + 16f * u)
            lineTo(bx - 6f * u, by + 30f * u)
            lineTo(bx + 8f * u, by + 11f * u)
            lineTo(bx + 1f * u, by + 11f * u)
            lineTo(bx + 5f * u, by)
            close()
        }
        if (gapTop > 60f * u) canvas.drawPath(bolt, paint)

        // --- Alt: düz bina ---
        val gy = groundY()
        paint.color = o.color
        canvas.drawRect(x, gapBottom, x + bw, gy, paint)
        // çatı şeridi
        paint.color = Color.argb(70, 0, 0, 0)
        canvas.drawRect(x - 3f * u, gapBottom, x + bw + 3f * u, gapBottom + 8f * u, paint)
        // pencereler
        val rnd = Random(o.windowSeed)
        val winW = 10f * u
        val winH = 12f * u
        val colGap = (bw - 3 * winW) / 4
        var wy = gapBottom + 18f * u
        while (wy + winH < gy - 10f * u) {
            for (col in 0 until 3) {
                val wx = x + colGap + col * (winW + colGap)
                paint.color = if (rnd.nextInt(4) == 0) Color.rgb(255, 236, 150) else Color.argb(120, 255, 255, 255)
                canvas.drawRect(wx, wy, wx + winW, wy + winH, paint)
            }
            wy += winH + 10f * u
        }
    }

    private fun drawGround(canvas: Canvas) {
        val gy = groundY()
        paint.color = Color.rgb(110, 190, 90)
        canvas.drawRect(0f, gy, w, gy + 14f * u, paint)
        paint.color = Color.rgb(222, 200, 140)
        canvas.drawRect(0f, gy + 14f * u, w, h, paint)
        paint.color = Color.rgb(90, 165, 75)
        var x = -groundOffset
        while (x < w) {
            canvas.drawRect(x, gy, x + 20f * u, gy + 14f * u, paint)
            x += 40f * u
        }
    }

    private fun drawPlane(canvas: Canvas) {
        val angle = when (state) {
            State.READY -> 0f
            else -> (velocity / u * 3.5f).coerceIn(-25f, 70f)
        }
        canvas.save()
        canvas.translate(planeX, planeY)
        canvas.rotate(angle)

        val L = planeW
        val H = planeH

        // kuyruk
        paint.color = Color.rgb(200, 40, 50)
        val tail = Path().apply {
            moveTo(-L * 0.45f, -H * 0.1f)
            lineTo(-L * 0.55f, -H * 1.1f)
            lineTo(-L * 0.3f, -H * 0.1f)
            close()
        }
        canvas.drawPath(tail, paint)

        // gövde
        paint.color = Color.WHITE
        canvas.drawRoundRect(RectF(-L / 2, -H / 2, L / 2, H / 2), H / 2, H / 2, paint)
        // gövde şeridi
        paint.color = Color.rgb(200, 40, 50)
        canvas.drawRect(-L * 0.42f, H * 0.05f, L * 0.4f, H * 0.22f, paint)

        // kanat
        paint.color = Color.rgb(170, 175, 190)
        val wing = Path().apply {
            moveTo(-L * 0.05f, 0f)
            lineTo(-L * 0.25f, H * 1.0f)
            lineTo(-L * 0.08f, H * 1.0f)
            lineTo(L * 0.15f, 0f)
            close()
        }
        canvas.drawPath(wing, paint)

        // kokpit camı
        paint.color = Color.rgb(60, 140, 210)
        canvas.drawRoundRect(RectF(L * 0.22f, -H * 0.38f, L * 0.42f, -H * 0.02f), 4f * u, 4f * u, paint)
        // yolcu pencereleri
        paint.color = Color.rgb(120, 170, 220)
        for (i in 0 until 4) {
            canvas.drawCircle(-L * 0.25f + i * L * 0.11f, -H * 0.15f, 1.6f * u, paint)
        }
        canvas.restore()
    }

    private fun drawHud(canvas: Canvas) {
        when (state) {
            State.READY -> {
                textPaint.textSize = 46f * u
                canvas.drawText("Gökyüzü Pilotu", w / 2, h * 0.22f, textPaint)
                textPaint.textSize = 24f * u
                canvas.drawText("Uçmak için dokun", w / 2, h * 0.62f, textPaint)
                if (best > 0) canvas.drawText("En iyi: $best", w / 2, h * 0.68f, textPaint)
            }
            State.PLAYING -> {
                textPaint.textSize = 56f * u
                canvas.drawText(score.toString(), w / 2, 90f * u, textPaint)
            }
            State.OVER -> {
                paint.color = Color.argb(110, 0, 0, 0)
                canvas.drawRect(0f, 0f, w, h, paint)
                textPaint.textSize = 46f * u
                canvas.drawText("Oyun Bitti", w / 2, h * 0.32f, textPaint)
                textPaint.textSize = 30f * u
                canvas.drawText("Skor: $score", w / 2, h * 0.42f, textPaint)
                canvas.drawText("En iyi: $best", w / 2, h * 0.48f, textPaint)
                textPaint.textSize = 22f * u
                canvas.drawText("Tekrar oynamak için dokun", w / 2, h * 0.60f, textPaint)
            }
        }
    }
}
