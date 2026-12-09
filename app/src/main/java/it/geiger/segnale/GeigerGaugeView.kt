package it.geiger.segnale

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/**
 * Quadrante analogico da contatore Geiger: ago con inerzia (molla smorzata),
 * scala logaritmica in CPM (clic al minuto), LED che lampeggia a ogni clic
 * e spia "VICINO" che si accende con l'allarme.
 */
class GeigerGaugeView(context: Context) : View(context) {

    /** Clic al secondo da mostrare (l'ago ci arriva con un po' di inerzia). */
    var cps = 0.0
    var alarm = false
    var caption = ""
    var engine: GeigerEngine? = null

    private val d = resources.displayMetrics.density
    private var needle = 0f
    private var velocity = 0f
    private var lastFrame = 0L
    private var lastClicks = 0L
    private var ledUntil = 0L

    // La scala va da 0,5 a 50 clic/s, cioè da 30 a 3000 CPM, in modo logaritmico.
    private val minCps = 0.5
    private val maxCps = 50.0
    private fun frac(v: Double) = (log10(v.coerceIn(minCps, maxCps) / minCps) / log10(maxCps / minCps)).toFloat()

    private val startDeg = 205f // angoli del Canvas: 270° = in alto
    private val sweepDeg = 130f

    private val panel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val face = Paint(Paint.ANTI_ALIAS_FLAG)
    private val screw = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(120, 124, 108) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(25, 22, 18); strokeCap = Paint.Cap.ROUND
    }
    private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 40, 30); style = Paint.Style.STROKE
    }
    private val tickText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 26, 20); textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 20, 20); strokeCap = Paint.Cap.ROUND
    }
    private val led = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 200, 170); textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 176, 40); textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val rect = RectF()
    private val faceRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        panel.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(58, 62, 46), Color.rgb(30, 33, 24), Shader.TileMode.CLAMP)
        faceRect.set(w * 0.2f, 6f * d, w * 0.8f, h - 6f * d)
        face.shader = LinearGradient(0f, faceRect.top, 0f, faceRect.bottom, Color.rgb(242, 234, 206), Color.rgb(214, 202, 165), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceAtMost(0.05f)
        lastFrame = now
        val w = width.toFloat()
        val h = height.toFloat()

        // Ogni nuovo clic: accende il LED e dà un piccolo "calcio" all'ago, come negli strumenti veri.
        engine?.let {
            val n = it.clickCount
            if (n != lastClicks) { lastClicks = n; ledUntil = now + 45; velocity += 0.25f }
        }
        // Molla smorzata (ω≈7,7 rad/s, ζ≈0,7): l'ago sale con decisione e oscilla appena.
        val target = if (cps <= 0.0) 0f else frac(cps)
        velocity += ((target - needle) * 60f - velocity * 11f) * dt
        needle = (needle + velocity * dt).coerceIn(-0.03f, 1.03f)

        // Pannello metallico con viti
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, 10f * d, 10f * d, panel)
        val m = 8f * d
        for (sx in floatArrayOf(m, w - m)) for (sy in floatArrayOf(m, h - m)) c.drawCircle(sx, sy, 3f * d, screw)

        // Quadrante color crema
        c.drawRoundRect(faceRect, 6f * d, 6f * d, face)
        val px = faceRect.centerX()
        val py = faceRect.bottom - 8f * d
        val r = min(faceRect.width() / 2f * 0.92f, (faceRect.height() - 12f * d) * 1.02f)

        // Zona rossa (ultimo quarto della scala)
        red.strokeWidth = 5f * d
        rect.set(px - r * 0.93f, py - r * 0.93f, px + r * 0.93f, py + r * 0.93f)
        c.drawArc(rect, startDeg + sweepDeg * 0.75f, sweepDeg * 0.25f, false, red)

        // Tacche: piccole ogni 5%, grandi con l'etichetta in CPM
        ink.strokeWidth = 1.2f * d
        var f = 0f
        while (f <= 1.0001f) {
            tick(c, px, py, r * 0.86f, r * 0.93f, f)
            f += 0.05f
        }
        ink.strokeWidth = 2.2f * d
        tickText.textSize = 9.5f * d
        for (cpm in intArrayOf(30, 60, 120, 300, 600, 1200, 3000)) {
            val ff = frac(cpm / 60.0)
            tick(c, px, py, r * 0.80f, r * 0.95f, ff)
            val a = Math.toRadians((startDeg + sweepDeg * ff).toDouble())
            c.drawText(
                if (cpm >= 1000) "${cpm / 1000}k" else "$cpm",
                px + r * 0.66f * cos(a).toFloat(), py + r * 0.66f * sin(a).toFloat() + 3.5f * d, tickText,
            )
        }
        tickText.textSize = 10f * d
        c.drawText("CPM", px, py - r * 0.30f, tickText)
        tickText.textSize = 7.5f * d
        c.drawText("SEGNALE BLE / WIFI", px, py - r * 0.18f, tickText)

        // Ago
        val na = Math.toRadians((startDeg + sweepDeg * needle).toDouble())
        needlePaint.strokeWidth = 2.4f * d
        c.drawLine(px, py, px + r * 0.94f * cos(na).toFloat(), py + r * 0.94f * sin(na).toFloat(), needlePaint)
        c.drawCircle(px, py, 5f * d, needlePaint)

        // Colonna sinistra: LED dei clic e spia "VICINO"
        val lx = w * 0.1f
        label.textSize = 8.5f * d
        led.color = if (now < ledUntil) Color.rgb(255, 60, 40) else Color.rgb(70, 20, 16)
        c.drawCircle(lx, h * 0.32f, 7f * d, led)
        c.drawText("CLIC", lx, h * 0.32f + 18f * d, label)
        val blink = alarm && (now / 150) % 2 == 0L
        led.color = if (blink) Color.rgb(255, 200, 40) else Color.rgb(70, 56, 16)
        c.drawCircle(lx, h * 0.72f, 7f * d, led)
        c.drawText("VICINO", lx, h * 0.72f + 18f * d, label)

        // Colonna destra: lettura digitale
        val rx = w * 0.9f
        digits.textSize = 17f * d
        c.drawText(String.format("%04d", (cps * 60).toInt().coerceIn(0, 9999)), rx, h * 0.40f, digits)
        c.drawText("CPM", rx, h * 0.40f + 14f * d, label)
        digits.textSize = 13f * d
        c.drawText(caption, rx, h * 0.80f, digits)

        postInvalidateOnAnimation()
    }

    private fun tick(c: Canvas, px: Float, py: Float, r1: Float, r2: Float, f: Float) {
        val a = Math.toRadians((startDeg + sweepDeg * f).toDouble())
        val co = cos(a).toFloat()
        val s = sin(a).toFloat()
        c.drawLine(px + r1 * co, py + r1 * s, px + r2 * co, py + r2 * s, ink)
    }
}
