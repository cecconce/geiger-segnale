package it.geiger.segnale

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sa dove ti sei spostato: conta i passi dall'accelerometro e li somma nella direzione in cui
 * punta il telefono. Niente permessi (il contapassi di Android ne chiederebbe uno).
 *
 * Un passo è un'oscillazione su-giù. Servono 3 oscillazioni a ritmo di camminata prima di
 * crederci (poi le prime 3 vengono recuperate): così alzare il telefono non conta come passo.
 */
class StepTracker {
    var x = 0.0; private set
    var y = 0.0; private set
    var steps = 0; private set

    private var gravity = Double.NaN
    private var smooth = 0.0
    private var lastSample = 0L
    private var armed = false
    private var high = 0.0
    private var low = 0.0
    private var lastStep = Long.MIN_VALUE / 2
    private var walking = false
    private val pending = ArrayList<DoubleArray>()

    fun reset() { x = 0.0; y = 0.0; steps = 0; pending.clear(); walking = false }

    fun onAccel(ax: Float, ay: Float, az: Float, timeMs: Long, headingRad: Double) {
        val m = sqrt((ax * ax + ay * ay + az * az).toDouble())
        if (gravity.isNaN()) { gravity = m; lastSample = timeMs; return }
        val dt = ((timeMs - lastSample) / 1000.0).coerceIn(0.0, 0.1)
        lastSample = timeMs
        gravity += (m - gravity) * dt
        smooth += ((m - gravity) - smooth) * min(1.0, dt / 0.06)

        high = max(high, smooth); low = min(low, smooth)
        if (smooth > UP) armed = true
        if (!armed || smooth >= DOWN) return
        armed = false
        val swing = high - low
        high = 0.0; low = smooth
        if (timeMs - lastStep < 280) return // troppo ravvicinato: rimbalzo dello stesso passo
        if (timeMs - lastStep > 1300) { walking = false; pending.clear() }
        lastStep = timeMs

        // Passo più lungo quando l'oscillazione è più ampia (formula di Weinberg)
        val length = (0.42 * swing.pow(0.25)).coerceIn(0.35, 0.85)
        val move = doubleArrayOf(length * sin(headingRad), length * cos(headingRad))
        if (walking) { walk(move); return }
        pending += move
        if (pending.size == 3) { walking = true; pending.forEach { walk(it) }; pending.clear() }
    }

    private fun walk(move: DoubleArray) { x += move[0]; y += move[1]; steps++ }

    private companion object {
        const val UP = 0.6    // m/s² sopra la gravità
        const val DOWN = -0.4 // m/s² sotto la gravità
    }
}

/**
 * Direzione (radianti, senso orario) verso cui punta il telefono, da una matrice di rotazione
 * 3×3 per righe. Somma il bordo alto e il retro del telefono: così vale sia tenendolo piatto
 * sia in piedi davanti a sé, senza il salto che fa getOrientation quando è verticale.
 */
fun headingFromRotation(r: FloatArray): Double =
    atan2((r[1] - r[2]).toDouble(), (r[4] - r[5]).toDouble())
