package it.geiger.segnale

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView

/** Una riga dell'elenco: striscia di colore, icona, nome, dettagli e tacche del segnale. */
@SuppressLint("ViewConstructor")
class DeviceRow(context: Context) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val stripe = View(context)
    private val icon = TextView(context).apply { textSize = 22f; gravity = Gravity.CENTER }
    private val name = TextView(context).apply {
        textSize = 16f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }
    private val detail = TextView(context).apply {
        textSize = 12.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }
    private val bars = SignalBars(context)
    private val dbm = TextView(context).apply {
        textSize = 11f; setTextColor(Color.rgb(170, 180, 172)); gravity = Gravity.CENTER
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(62)
        addView(stripe, LayoutParams(px(4), px(44)))
        addView(icon, LayoutParams(px(46), WRAP_CONTENT))
        val texts = LinearLayout(context).apply { orientation = VERTICAL; addView(name); addView(detail) }
        addView(texts, LayoutParams(0, WRAP_CONTENT, 1f))
        val right = LinearLayout(context).apply {
            orientation = VERTICAL; gravity = Gravity.CENTER
            addView(bars, LayoutParams(px(34), px(24))); addView(dbm)
        }
        addView(right, LayoutParams(px(66), WRAP_CONTENT))
    }

    fun bind(iconText: String, title: String, info: String, inUse: Boolean, color: Int, rssi: Int, strength: Float, dim: Boolean) {
        icon.text = iconText
        name.text = title
        detail.text = info
        detail.setTextColor(if (inUse) Color.rgb(255, 120, 95) else Color.rgb(160, 172, 163))
        stripe.setBackgroundColor(color)
        dbm.text = "$rssi dBm"
        bars.strength = strength
        bars.invalidate()
        alpha = if (dim) 0.45f else 1f
    }

    private fun px(v: Int) = (v * d).toInt()

    private class SignalBars(context: Context) : View(context) {
        var strength = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val n = 5
            val w = width / (n * 1.4f)
            val lit = (strength * n + 0.5f).toInt().coerceIn(0, n)
            for (i in 0 until n) {
                p.color = if (i < lit) Color.rgb(70, 235, 120) else Color.rgb(48, 58, 51)
                val x = i * w * 1.4f
                c.drawRect(x, height * (1f - (i + 1f) / n), x + w, height.toFloat(), p)
            }
        }
    }
}
