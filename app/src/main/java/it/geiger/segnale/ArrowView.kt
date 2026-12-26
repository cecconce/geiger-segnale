package it.geiger.segnale

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * La freccia che ti porta alla fonte, come l'ago di una bussola: in alto = davanti a te.
 * Il colore dice quanto fidarsi (grigio = incerta, ambra = probabile, verde = sicura) e
 * l'arco sul bordo quanto è larga l'incertezza. Finché non c'è una stima mostra i passi che mancano.
 */
class ArrowView(context: Context) : View(context) {

    /** Direzione della fonte e del telefono (radianti, stesso riferimento). null = non ancora nota. */
    var bearingRad: Double? = null
    var headingRad = 0.0
    var confidence = 0.0
    /** 0..1: quanto manca alla prima freccia. */
    var progress = 0f
    var veryClose = false
    var lost = false

    private val d = resources.displayMetrics.density
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var lastFrame = 0L
    private var vx = 0.0 // direzione mostrata, come vettore: si ammorbidisce senza saltare a 360°
    private var vy = 0.0

    private val dial = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * d; color = Color.rgb(50, 72, 56)
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * d; color = Color.rgb(80, 110, 88) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 9f * d; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val arrow = Path()
    private val box = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        radius = (min(w, h) / 2f - 10f * d).coerceAtLeast(1f)
        dial.shader = RadialGradient(cx, cy, radius, Color.rgb(24, 40, 30), Color.rgb(8, 14, 10), Shader.TileMode.CLAMP)
        arrow.reset()
        arrow.moveTo(0f, -radius * 0.74f)
        arrow.lineTo(radius * 0.46f, radius * 0.46f)
        arrow.lineTo(0f, radius * 0.22f)
        arrow.lineTo(-radius * 0.46f, radius * 0.46f)
        arrow.close()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.0 else ((now - lastFrame) / 1000.0).coerceAtMost(0.1)
        lastFrame = now

        c.drawCircle(cx, cy, radius, dial)
        c.drawCircle(cx, cy, radius, rim)
        for (deg in 0 until 360 step 30) {
            c.save(); c.rotate(deg.toFloat(), cx, cy)
            c.drawLine(cx, cy - radius, cx, cy - radius + (if (deg == 0) 16f else 8f) * d, tick)
            c.restore()
        }
        val b = bearingRad
        if (b == null) { vx = 0.0; vy = 0.0 }
        when {
            veryClose -> drawHere(c, now)
            b == null -> drawProgress(c)
            else -> drawArrow(c, b, dt)
        }
        postInvalidateOnAnimation()
    }

    private fun drawArrow(c: Canvas, b: Double, dt: Double) {
        if (hypot(vx, vy) < 1e-3) { vx = sin(b); vy = cos(b) }
        val k = min(1.0, dt / 0.35)
        vx += k * (sin(b) - vx); vy += k * (cos(b) - vy)
        val deg = Math.toDegrees(atan2(vx, vy) - headingRad).toFloat()
        val color = when {
            lost -> Color.rgb(95, 100, 97)
            confidence >= SURE -> Color.rgb(70, 235, 120)
            confidence >= LIKELY -> Color.rgb(255, 190, 60)
            else -> Color.rgb(165, 175, 168)
        }
        // deviazione standard circolare: con sicurezza 0,8 sono circa ±38°
        val spread = Math.toDegrees(sqrt(-2 * ln(confidence.coerceIn(0.05, 0.999)))).toFloat().coerceIn(6f, 100f)
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        arc.color = color; arc.alpha = 150
        c.drawArc(box, deg - 90f - spread, 2 * spread, false, arc)

        c.save()
        c.translate(cx, cy); c.rotate(deg)
        fill.color = color
        fill.style = if (confidence >= LIKELY) Paint.Style.FILL else Paint.Style.STROKE
        fill.strokeWidth = 5f * d; fill.strokeJoin = Paint.Join.ROUND
        c.drawPath(arrow, fill)
        c.restore()
    }

    private fun drawProgress(c: Canvas) {
        box.set(cx - radius * 0.8f, cy - radius * 0.8f, cx + radius * 0.8f, cy + radius * 0.8f)
        arc.color = Color.rgb(45, 60, 50); arc.alpha = 255
        c.drawArc(box, -90f, 360f, false, arc)
        arc.color = Color.rgb(255, 190, 60)
        c.drawArc(box, -90f, 360f * progress.coerceIn(0f, 1f), false, arc)
        big.textSize = radius * 0.42f
        c.drawText("👣", cx, cy + radius * 0.06f, big)
        big.textSize = radius * 0.15f
        c.drawText("CAMMINA", cx, cy + radius * 0.34f, big)
    }

    private fun drawHere(c: Canvas, now: Long) {
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 5f * d
        for (i in 0..2) {
            val f = ((now % 900) / 900f + i / 3f) % 1f
            fill.color = Color.rgb(255, 60, 45); fill.alpha = (255 * f).toInt()
            c.drawCircle(cx, cy, radius * (1f - f * 0.6f), fill)
        }
        big.textSize = radius * 0.5f
        c.drawText("QUI", cx, cy + radius * 0.18f, big)
    }

    companion object {
        const val SHOW = 0.3
        const val LIKELY = 0.55
        const val SURE = 0.8
    }
}
