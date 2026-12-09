package it.geiger.segnale

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/**
 * Schermo radar a fosfori verdi.
 * - In alto c'è sempre la direzione verso cui stai guardando (la corona della bussola ruota).
 * - Il raggio è la distanza stimata, in scala logaritmica (i primi metri sono i più importanti).
 * - La fonte seguita, quando la direzione è stata davvero stimata (giro su te stesso), è una
 *   FRECCIA dal centro: fissa rispetto alla stanza come l'ago di una bussola, quindi quando ti
 *   volti verso la fonte punta in alto. Prima del giro è un anello tratteggiato alla sua distanza:
 *   "è a ~2 m, ma non so dove" (una freccia o un puntino a un angolo inventato ingannerebbero).
 * - Sul bordo, gli archi accesi mostrano in quali direzioni hai già guardato durante il giro.
 */
class RadarView(context: Context) : View(context) {

    class Blip(
        val id: String,
        /** Gradi rispetto al Nord; ha senso solo se [directionKnown]. */
        val angleDeg: Float,
        val directionKnown: Boolean,
        /** Direzione sicura (freccia piena) o solo probabile (spicchio + freccia vuota). */
        val confident: Boolean,
        val uncertaintyDeg: Float,
        val meters: Double,
        val score: Int,
        val label: String,
        val followed: Boolean,
        val selected: Boolean,
        val inBaseline: Boolean,
        val stale: Boolean,
    )

    var blips: List<Blip> = emptyList()
    var heading = 0f
    var veryClose = false
    var maxMeters = 12.0
    var onBlipTap: ((String) -> Unit)? = null
    /** Settori di bussola (riferiti al Nord) già coperti nel giro per la fonte seguita. */
    var coverage: BooleanArray? = null

    private val d = resources.displayMetrics.density
    private val sweepSpeed = 120f // gradi al secondo: un giro ogni 3 s
    private var sweep = 0f
    private var lastFrame = 0L
    private val hitIds = ArrayList<String>()
    private val hitX = ArrayList<Float>()
    private val hitY = ArrayList<Float>()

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
    private val compassText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * d; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val sweepLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 255, 180); strokeWidth = 2f * d
    }
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * d; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val alarmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(255, 50, 40)
    }
    private val alarmText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 70, 60); textSize = 20f * d; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val youPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 255, 180) }
    private val youPath = Path()
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f * d
    }
    private val unknownRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * d
        pathEffect = DashPathEffect(floatArrayOf(10f * d, 7f * d), 0f)
    }
    private val arcRect = RectF()
    private val wedgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val arrowPath = Path()
    private val aheadText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 255, 180); textSize = 15f * d; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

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

        hitIds.clear(); hitX.clear(); hitY.clear()
        // prima i normali, per ultimi quelli seguiti/selezionati (così restano sopra)
        for (b in blips.sortedBy { (if (it.followed) 1 else 0) + (if (it.selected) 2 else 0) }) drawBlip(c, b, now)

        // "tu" al centro: triangolino che punta dove guardi
        youPath.reset()
        youPath.moveTo(cx, cy - 9f * d)
        youPath.lineTo(cx - 6f * d, cy + 6f * d)
        youPath.lineTo(cx + 6f * d, cy + 6f * d)
        youPath.close()
        c.drawPath(youPath, youPaint)

        c.drawCircle(cx, cy, radius, rimPaint)
        if (veryClose) {
            val pulse = (sin(now / 80.0) * 0.5 + 0.5).toFloat()
            alarmPaint.strokeWidth = (3f + 7f * pulse) * d
            alarmPaint.alpha = (110 + 145 * pulse).toInt()
            c.drawCircle(cx, cy, radius - 2f * d, alarmPaint)
            alarmText.alpha = (150 + 105 * pulse).toInt()
            c.drawText("MOLTO VICINO", cx, cy + radius * 0.62f, alarmText)
        }
        drawCoverage(c) // sopra l'allarme, così il giro si vede sempre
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
        // corona della bussola: ruota al contrario del telefono, così il Nord resta al suo posto
        for (deg in 0 until 360 step 10) {
            val a = Math.toRadians((deg - heading).toDouble())
            val len = when { deg % 90 == 0 -> 11f * d; deg % 30 == 0 -> 7f * d; else -> 3.5f * d }
            val s = sin(a).toFloat()
            val co = cos(a).toFloat()
            c.drawLine(cx + radius * s, cy - radius * co, cx + (radius - len) * s, cy - (radius - len) * co, ringPaint)
        }
        for ((deg, lbl) in listOf(0 to "N", 90 to "E", 180 to "S", 270 to "O")) {
            val a = Math.toRadians((deg - heading).toDouble())
            val r = radius - 21f * d
            compassText.color = if (deg == 0) Color.rgb(255, 90, 70) else Color.argb(210, 90, 255, 140)
            c.drawText(lbl, cx + r * sin(a).toFloat(), cy - r * cos(a).toFloat() + 4f * d, compassText)
        }
    }

    /** Archi sul bordo: verdi dove hai già guardato durante il giro, arancioni dove manca. */
    private fun drawCoverage(c: Canvas) {
        val cov = coverage ?: return
        val step = 360f / cov.size
        val r = radius - 3f * d
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        for (k in cov.indices) {
            coverPaint.color = if (cov[k]) Color.argb(230, 90, 255, 140) else Color.argb(110, 255, 130, 50)
            // settore k = gradi [k·step, (k+1)·step) dal Nord; sullo schermo si toglie heading,
            // e gli archi del Canvas partono da Est, quindi −90°
            c.drawArc(arcRect, k * step - heading - 90f + 2f, step - 4f, false, coverPaint)
        }
    }

    private fun colorFor(b: Blip) = when {
        b.inBaseline -> Color.rgb(110, 135, 118)
        b.score >= 60 -> Color.rgb(255, 70, 60)
        b.score >= 30 -> Color.rgb(255, 190, 60)
        else -> Color.rgb(90, 255, 140)
    }

    private fun drawBlip(c: Canvas, b: Blip, now: Long) {
        if (!b.directionKnown) {
            // Direzione ignota: niente puntino inventato. Solo la fonte seguita compare,
            // come anello tratteggiato alla sua distanza ("è qui intorno, a ~X m").
            if (b.followed) {
                val r = radiusFor(b.meters)
                val pulse = (sin(now / 220.0) * 0.5 + 0.5).toFloat()
                unknownRing.color = colorFor(b)
                unknownRing.alpha = (110 + 120 * pulse).toInt()
                c.drawCircle(cx, cy, r, unknownRing)
                labelPaint.color = colorFor(b)
                labelPaint.alpha = 230
                labelPaint.textAlign = Paint.Align.CENTER
                c.drawText("${b.label} · direzione ?", cx, cy + r + 14f * d, labelPaint)
            }
            return
        }
        val screenDeg = b.angleDeg - heading
        val a = Math.toRadians(screenDeg.toDouble())
        val r = radiusFor(b.meters)
        if (!b.confident && b.followed) {
            // Direzione probabile: spicchio largo quanto l'incertezza, dal centro fino alla distanza stimata
            wedgePaint.color = colorFor(b)
            wedgePaint.alpha = 55
            val rr = r + 18f * d
            arcRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            c.drawArc(arcRect, screenDeg - 90f - b.uncertaintyDeg, 2 * b.uncertaintyDeg, true, wedgePaint)
        }
        if (b.followed) { drawArrow(c, b, screenDeg, now); return }
        val x = cx + r * sin(a).toFloat()
        val y = cy - r * cos(a).toFloat()
        hitIds += b.id; hitX += x; hitY += y

        // Bagliore residuo: massimo quando il fascio è appena passato, poi sfuma (come i fosfori veri)
        val delta = ((sweep - screenDeg) % 360f + 360f) % 360f
        val glow = (0.25 + 0.75 * exp(-(delta / sweepSpeed) / 1.1)).toFloat()
        val base = colorFor(b)
        val fade = if (b.stale) 0.35f else 1f
        val core = (3.5f + b.score / 100f * 3.5f + if (b.followed) 2f else 0f) * d

        blipPaint.style = Paint.Style.FILL
        blipPaint.color = base
        blipPaint.alpha = (40 * glow * fade).toInt(); c.drawCircle(x, y, core * 3f, blipPaint)
        blipPaint.alpha = (90 * glow * fade).toInt(); c.drawCircle(x, y, core * 1.8f, blipPaint)
        blipPaint.alpha = (255 * glow * fade).toInt()
        if (!b.confident) { blipPaint.style = Paint.Style.STROKE; blipPaint.strokeWidth = 2.2f * d }
        c.drawCircle(x, y, core, blipPaint)

        if (b.selected || b.followed) {
            val pulse = (sin(now / 160.0) * 0.5 + 0.5).toFloat()
            blipPaint.style = Paint.Style.STROKE
            blipPaint.strokeWidth = 1.6f * d
            blipPaint.alpha = (120 + 120 * pulse).toInt()
            c.drawCircle(x, y, core + (8f + 6f * pulse) * d, blipPaint)
        }
        if (b.selected || b.followed || b.score >= 60) {
            labelPaint.color = base
            labelPaint.alpha = (230 * fade).toInt()
            val left = x > cx
            labelPaint.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT
            val text = if (b.confident) b.label else "${b.label} · probabile"
            c.drawText(text, if (left) x - core - 6f * d else x + core + 6f * d, y - core - 4f * d, labelPaint)
        }
    }

    /**
     * Freccia dal centro verso la fonte seguita. Il Canvas ruota in senso orario come i nostri
     * angoli sullo schermo (0° = in alto), quindi basta disegnarla "verso l'alto" e ruotare.
     */
    private fun drawArrow(c: Canvas, b: Blip, screenDeg: Float, now: Long) {
        val base = colorFor(b)
        val fade = if (b.stale) 0.4f else 1f
        val off = ((screenDeg % 360f) + 540f) % 360f - 180f // -180..180, 0 = davanti a te
        val ahead = abs(off) < 15f
        val pulse = (sin(now / 140.0) * 0.5 + 0.5).toFloat()
        val len = radius * 0.74f
        val head = 30f * d

        c.save()
        c.rotate(screenDeg, cx, cy)
        arrowPaint.color = base
        arrowPaint.alpha = ((if (b.confident) 255 else 170) * fade).toInt()
        arrowPaint.style = Paint.Style.STROKE
        arrowPaint.strokeWidth = (if (ahead) 9f + 3f * pulse else 8f) * d
        c.drawLine(cx, cy - 16f * d, cx, cy - len + head * 0.7f, arrowPaint)
        arrowPath.reset()
        arrowPath.moveTo(cx, cy - len)
        arrowPath.lineTo(cx - head * 0.65f, cy - len + head)
        arrowPath.lineTo(cx + head * 0.65f, cy - len + head)
        arrowPath.close()
        // freccia piena = direzione sicura; solo contorno = probabile
        arrowPaint.style = if (b.confident) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        arrowPaint.strokeWidth = 3f * d
        c.drawPath(arrowPath, arrowPaint)
        c.restore()

        val a = Math.toRadians(screenDeg.toDouble())
        val tipX = cx + len * sin(a).toFloat()
        val tipY = cy - len * cos(a).toFloat()
        hitIds += b.id; hitX += tipX; hitY += tipY

        labelPaint.color = base
        labelPaint.alpha = (230 * fade).toInt()
        labelPaint.textAlign = Paint.Align.CENTER
        val text = "${b.label} ≈${"%.1f".format(b.meters)} m" + when {
            b.stale -> " · ultimo giro"
            b.confident -> ""
            else -> " · probabile"
        }
        val ty = if (tipY < cy) tipY - 10f * d else tipY + 22f * d
        c.drawText(text, tipX.coerceIn(cx - radius * 0.6f, cx + radius * 0.6f), ty, labelPaint)
        if (ahead) {
            aheadText.alpha = (150 + 105 * pulse).toInt()
            c.drawText("▲ DAVANTI A TE: CAMMINA DRITTO", cx, cy + radius * 0.4f, aheadText)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            var best = -1
            var bestDist = 32f * d
            for (i in hitIds.indices) {
                val dist = hypot(hitX[i] - e.x, hitY[i] - e.y)
                if (dist < bestDist) { bestDist = dist; best = i }
            }
            if (best >= 0) onBlipTap?.invoke(hitIds[best])
        }
        return true
    }
}
