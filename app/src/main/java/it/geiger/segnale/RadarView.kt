package it.geiger.segnale

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/**
 * Schermo radar a fosfori verdi che mostra SOLO la distanza.
 *
 * Il telefono ha una sola antenna Bluetooth: misura quanto è forte il segnale, non da dove
 * arriva. Per questo non ci sono puntini a un angolo (sembrerebbero una posizione e
 * ingannerebbero): la fonte seguita è un cerchio alla sua distanza stimata, in scala
 * logaritmica (i primi metri sono i più importanti). Mentre cammini, se il cerchio si
 * stringe ti stai avvicinando. Il fascio che gira è solo scena.
 */
class RadarView(context: Context) : View(context) {

    class Target(
        val meters: Double,
        val score: Int,
        val label: String,
        val inBaseline: Boolean,
        val stale: Boolean,
    )

    var target: Target? = null
    var veryClose = false
    var maxMeters = 12.0

    private val d = resources.displayMetrics.density
    private val sweepSpeed = 120f // gradi al secondo: un giro ogni 3 s
    private var sweep = 0f
    private var lastFrame = 0L

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private val rot = Matrix()
    private var trail: SweepGradient? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = Color.argb(150, 40, 200, 90)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = Color.argb(70, 40, 200, 90)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * d; color = Color.rgb(24, 70, 40)
    }
    private val ringText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 90, 255, 140); textSize = 9.5f * d; typeface = Typeface.MONOSPACE
    }
    private val sweepLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 255, 180); strokeWidth = 2f * d
    }
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val targetRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * d; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val alarmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(255, 50, 40)
    }
    private val alarmText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 70, 60); textSize = 20f * d; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val youPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 255, 180) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        radius = min(w, h) / 2f - 8f * d
        bgPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(Color.rgb(12, 50, 26), Color.rgb(5, 24, 12), Color.rgb(1, 9, 4)),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP,
        )
        // La scia del fascio: trasparente dietro, verde brillante sulla linea.
        trail = SweepGradient(
            cx, cy,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(45, 60, 255, 120), Color.argb(160, 100, 255, 150)),
            floatArrayOf(0f, 0.6f, 0.88f, 1f),
        )
        trailPaint.shader = trail
    }

    private fun radiusFor(m: Double): Float =
        (radius * (ln(1 + m.coerceIn(0.0, maxMeters)) / ln(1 + maxMeters))).toFloat()

    private fun colorFor(t: Target) = when {
        t.inBaseline -> Color.rgb(110, 135, 118)
        t.score >= 60 -> Color.rgb(255, 70, 60)
        t.score >= 30 -> Color.rgb(255, 190, 60)
        else -> Color.rgb(90, 255, 140)
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1000f).coerceAtMost(0.1f)
        lastFrame = now
        sweep = (sweep + sweepSpeed * dt) % 360f

        c.drawCircle(cx, cy, radius, bgPaint)
        drawGrid(c)

        // Fascio rotante con scia (lo SweepGradient parte "a ore 3", quindi -90°)
        rot.setRotate(sweep - 90f, cx, cy)
        trail?.setLocalMatrix(rot)
        c.drawCircle(cx, cy, radius, trailPaint)
        val sa = Math.toRadians(sweep.toDouble())
        c.drawLine(cx, cy, cx + radius * sin(sa).toFloat(), cy - radius * cos(sa).toFloat(), sweepLine)

        target?.let { drawTarget(c, it, now) }

        c.drawCircle(cx, cy, 5f * d, youPaint) // tu, al centro
        c.drawCircle(cx, cy, radius, rimPaint)
        if (veryClose) {
            val pulse = (sin(now / 80.0) * 0.5 + 0.5).toFloat()
            alarmPaint.strokeWidth = (3f + 7f * pulse) * d
            alarmPaint.alpha = (110 + 145 * pulse).toInt()
            c.drawCircle(cx, cy, radius - 2f * d, alarmPaint)
            alarmText.alpha = (150 + 105 * pulse).toInt()
            c.drawText("MOLTO VICINO", cx, cy + radius * 0.62f, alarmText)
        }
        postInvalidateOnAnimation()
    }

    private fun drawGrid(c: Canvas) {
        for (m in doubleArrayOf(0.5, 1.0, 2.0, 4.0, 8.0)) {
            val r = radiusFor(m)
            c.drawCircle(cx, cy, r, ringPaint)
            c.drawText(if (m < 1) "50cm" else "${m.toInt()}m", cx + 3f * d, cy - r - 2f * d, ringText)
        }
        c.drawLine(cx - radius, cy, cx + radius, cy, gridPaint)
        c.drawLine(cx, cy - radius, cx, cy + radius, gridPaint)
    }

    /** La fonte seguita: un disco tenue fino alla sua distanza, con il bordo che pulsa. */
    private fun drawTarget(c: Canvas, t: Target, now: Long) {
        val r = radiusFor(t.meters)
        val base = colorFor(t)
        val fade = if (t.stale) 0.35f else 1f
        val pulse = (sin(now / 200.0) * 0.5 + 0.5).toFloat()

        discPaint.color = base
        discPaint.alpha = (35 * fade).toInt()
        c.drawCircle(cx, cy, r, discPaint)
        targetRing.color = base
        targetRing.strokeWidth = (3f + 2f * pulse) * d
        targetRing.alpha = ((170 + 85 * pulse) * fade).toInt()
        c.drawCircle(cx, cy, r, targetRing)

        labelPaint.color = base
        labelPaint.alpha = (235 * fade).toInt()
        val text = "${t.label} ≈${"%.1f".format(t.meters)} m"
        // sotto il cerchio se c'è posto, altrimenti dentro, appena sotto il centro
        val y = if (r < radius * 0.8f) cy + r + 16f * d else cy + 22f * d
        c.drawText(text, cx, y, labelPaint)
    }
}
