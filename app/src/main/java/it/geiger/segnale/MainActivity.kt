package it.geiger.segnale

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Due schermate:
 *  1. ELENCO: tutti i dispositivi Bluetooth e WiFi sentiti finora, dal più vicino. Ne tocchi uno...
 *  2. RICERCA: ...e una freccia ti porta da lui, con i clic che accelerano mentre ti avvicini.
 *
 * Tutti i tempi sono in millisecondi dall'accensione (elapsedRealtime), lo stesso orologio
 * che Android usa per datare scansioni e sensori.
 */
@SuppressLint("MissingPermission", "SetTextI18n")
@Suppress("DEPRECATION")
class MainActivity : Activity() {

    /** @property staleMs dopo quanto silenzio il segnale si considera perso (il WiFi è lento di suo). */
    private enum class Radio(val label: String, val staleMs: Long) {
        BLE("Bluetooth", 6_000), CLASSIC("Bluetooth", 40_000), WIFI("WiFi", 45_000)
    }

    private enum class Filter { ALL, BLUETOOTH, WIFI }

    private class Source(val id: String, var radio: Radio, val firstSeen: Long) {
        var name = ""
        var lastSeen = Long.MIN_VALUE / 2
        var cls = Classification(Kind.OTHER, "")
        var activityTime = Long.MIN_VALUE / 2
        val kalman = RssiKalman()
        var filtered = -100.0
        var rssi = -100 // ultima lettura, senza filtro

        /** Unisce la nuova classificazione senza perdere quella vecchia per un pacchetto "anonimo". */
        fun merge(c: Classification, now: Long) {
            val kind = if (c.kind != Kind.OTHER) c.kind else cls.kind
            val vendor = c.vendor.ifBlank { cls.vendor }
            val act = when {
                c.activity != Usage.UNKNOWN -> { activityTime = now; c.activity }
                now - activityTime < 8_000 -> cls.activity // l'ultimo stato vale ancora per 8 s
                else -> Usage.UNKNOWN
            }
            cls = Classification(kind, vendor, act, c.rssiAt1m ?: cls.rssiAt1m)
        }
    }

    /** Dove ero e verso dove guardavo a un certo istante. */
    private class Fix(val time: Long, val x: Double, val y: Double, val heading: Double)

    // ---- dispositivi
    private val sources = HashMap<String, Source>()
    private var rows = listOf<Source>()
    private var filter = Filter.ALL
    private var roomIds = mutableSetOf<String>()
    private var connectedBssid: String? = null
    private var lastSort = 0L
    private var fingerDown = false
    private var scrolling = false

    // ---- ricerca
    private var targetId: String? = null
    private val locator = SourceLocator()
    private val tracker = StepTracker()
    private val trail = ArrayDeque<Fix>()
    private var heading = 0.0
    private var estimate: SourceLocator.Estimate? = null
    private var arrowShown = false
    private var veryClose = false
    private var soundOn = true
    private var lastVibration = 0L
    private var glyphBeat = false
    private var flashText: String? = null
    private var flashUntil = 0L

    // ---- scansioni
    private var bleStartedAt = 0L
    private var lastBleResult = 0L
    private var lastWifiScan = 0L
    private var lastDiscovery = 0L
    private var scanStartedAt = 0L
    private var receiverOn = false
    private var askedPermissions = false

    private val geiger = GeigerEngine()
    private val glyph by lazy { GlyphLight(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("geiger", MODE_PRIVATE) }
    private var btAt1m = -60.0
    private var wifiAt1m = -42.0

    private lateinit var listScreen: LinearLayout
    private lateinit var searchScreen: LinearLayout
    private lateinit var countText: TextView
    private lateinit var listHint: TextView
    private lateinit var chips: Map<Filter, Button>
    private lateinit var arrow: ArrowView
    private lateinit var gauge: GeigerGaugeView
    private lateinit var targetText: TextView
    private lateinit var distanceText: TextView
    private lateinit var guideText: TextView
    private lateinit var btnSound: Button

    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java) }
    private val btAdapter by lazy { getSystemService(BluetoothManager::class.java)?.adapter }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Vibrator::class.java)
    }

    // ------------------------------------------------------- Ciclo di vita

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        btAt1m = prefs.getFloat("rssi1m", -60f).toDouble()
        wifiAt1m = prefs.getFloat("rssi1mWifi", -42f).toDouble()
        roomIds = prefs.getStringSet("baseline", emptySet())!!.toMutableSet()

        listScreen = buildListScreen()
        searchScreen = buildSearchScreen()
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(10, 13, 10))
            addView(listScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(searchScreen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        // Da Android 15 le app vengono disegnate anche sotto barra di stato e barra dei gesti:
        // senza questo, la prima riga di pulsanti finisce sotto l'orologio e non si tocca.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = bars.top; bottom = bars.bottom
            } else {
                top = insets.systemWindowInsetTop; bottom = insets.systemWindowInsetBottom
            }
            v.setPadding(dp(12), top + dp(6), dp(12), bottom + dp(4))
            insets
        }
        setContentView(root)
        showScreens()
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) startScanning()
        else if (!askedPermissions) {
            // Una volta sola: la finestra dei permessi ci fa ripassare da qui, e chi rifiuta la rivedrebbe all'infinito.
            askedPermissions = true
            requestPermissions(neededPermissions() + Manifest.permission.ACCESS_COARSE_LOCATION, 1)
        }
        glyph.connect()
        if (targetId != null) startTracking() // mentre l'app era chiusa potresti esserti spostato
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        stopScanning()
        stopTracking()
        glyph.disconnect()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasPermissions() && !receiverOn) startScanning()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (targetId != null) backToList() else super.onBackPressed()
    }

    // ---------------------------------------------------- Schermata elenco

    private fun buildListScreen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(22f, Color.WHITE, bold = true).apply { text = "Cosa cerchi?"; gravity = Gravity.START })
        countText = label(13f, Color.rgb(160, 172, 163)).apply { gravity = Gravity.START }
        addView(countText)

        val row = LinearLayout(context)
        chips = mapOf(
            Filter.ALL to button("Tutti") { setFilter(Filter.ALL) },
            Filter.BLUETOOTH to button("Bluetooth") { setFilter(Filter.BLUETOOTH) },
            Filter.WIFI to button("WiFi") { setFilter(Filter.WIFI) },
        )
        chips.values.forEach { row.addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        val list = ListView(context).apply {
            adapter = rowsAdapter
            divider = ColorDrawable(Color.rgb(32, 40, 34)); dividerHeight = 1
            setOnItemClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let { search(it) } }
            // Mentre tocchi o scorri, l'elenco non si muove: altrimenti sceglieresti la riga sbagliata.
            setOnTouchListener { _, e ->
                fingerDown = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
                false
            }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView, state: Int) {
                    scrolling = state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                }
                override fun onScroll(v: AbsListView, first: Int, visible: Int, total: Int) = Unit
            })
        }
        addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })

        listHint = label(12.5f, Color.LTGRAY).apply {
            maxLines = 3; minLines = 2
            setOnClickListener { if (!hasPermissions()) openAppSettings() }
        }
        addView(listHint)
        val base = button("Segna come aula vuota") { memorizeRoom() }
        base.setOnLongClickListener { roomIds.clear(); saveBaseline(); flash("Aula dimenticata."); true }
        addView(base, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private val rowsAdapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? DeviceRow ?: DeviceRow(this@MainActivity)
            val s = rows[position]
            val age = SystemClock.elapsedRealtime() - s.lastSeen
            val gone = goneFromList(s, age)
            val room = s.id in roomIds
            val info = listOf(
                s.radio.label,
                if (gone) "visto ${ago(age)} fa" else "≈ %.1f m".format(metersOf(s)),
                if (gone) "" else s.cls.activity.label,
                if (s.id == connectedBssid) "connessa" else "",
                if (room) "dell'aula" else "",
                s.id.takeLast(5),
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val score = scoreOf(s)
            val color = when {
                room || gone -> Color.rgb(70, 78, 72)
                score >= 60 -> Color.rgb(255, 80, 60)
                score >= 30 -> Color.rgb(255, 190, 60)
                else -> Color.rgb(60, 190, 100)
            }
            row.bind(
                iconOf(s), titleOf(s), info, s.cls.activity.inUse && !gone, color, s.filtered.toInt(),
                ((s.filtered - at1m(s) + 40) / 45).toFloat().coerceIn(0f, 1f), dim = gone,
            )
            return row
        }
    }

    private fun setFilter(f: Filter) { filter = f; lastSort = 0L; refreshList() }

    /** Nell'elenco sono più paziente che nella ricerca: molti dispositivi trasmettono di rado. */
    private fun goneFromList(s: Source, age: Long) = age > max(20_000L, s.radio.staleMs)

    /** I valori si aggiornano ogni secondo, l'ordine solo ogni 5 (appena aperto, subito): così le righe non scappano. */
    private fun refreshList() {
        chips.forEach { (f, b) -> b.alpha = if (f == filter) 1f else 0.45f }
        val nBt = sources.values.count { it.radio != Radio.WIFI }
        countText.text = "${sources.size} dispositivi: $nBt Bluetooth, ${sources.size - nBt} WiFi"
        val now = SystemClock.elapsedRealtime()
        listHint.text = if (!hasPermissions())
            "⚠ Mancano i permessi. Tocca qui, apri Autorizzazioni e consenti Dispositivi vicini e Posizione (precisa)."
        else flashText?.takeIf { now < flashUntil }
            ?: "Tocca un dispositivo e la freccia ti porta da lui. I più vicini sono in alto, chi sparisce resta in fondo."
        if (fingerDown || scrolling) return
        if (now - lastSort > 5_000 || now - scanStartedAt < 8_000) {
            lastSort = now
            rows = sources.values.filter {
                filter == Filter.ALL || (it.radio == Radio.WIFI) == (filter == Filter.WIFI)
            }.sortedWith(
                compareBy<Source> { goneFromList(it, now - it.lastSeen) }.thenBy { it.id in roomIds }
                    .thenByDescending { it.filtered - at1m(it) }
            )
        }
        rowsAdapter.notifyDataSetChanged()
    }

    /** Da fare ad aula vuota: proiettore, LIM, il tuo telefono... restano in elenco, ma in fondo e grigi. */
    private fun memorizeRoom() {
        roomIds.addAll(sources.keys)
        saveBaseline()
        flash("${roomIds.size} dispositivi segnati come dell'aula (tieni premuto per annullare).")
    }

    private fun saveBaseline() {
        prefs.edit().putStringSet("baseline", HashSet(roomIds)).apply()
        lastSort = 0L
    }

    // --------------------------------------------------- Schermata ricerca

    private fun buildSearchScreen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(button("‹ Elenco") { backToList() }, LinearLayout.LayoutParams(dp(104), WRAP_CONTENT))
        targetText = label(17f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        top.addView(targetText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        addView(top)

        arrow = ArrowView(context)
        addView(arrow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        guideText = label(19f, Color.WHITE, bold = true).apply { minLines = 2; maxLines = 2 }
        addView(guideText)
        distanceText = label(15f, Color.rgb(90, 255, 140)).apply { typeface = Typeface.MONOSPACE; maxLines = 1 }
        addView(distanceText)
        gauge = GeigerGaugeView(context).apply { engine = geiger }
        addView(gauge, LinearLayout.LayoutParams(MATCH_PARENT, dp(118)).apply { topMargin = dp(6) })

        val row = LinearLayout(context)
        btnSound = button("") { soundOn = !soundOn; applySound() }
        for (b in listOf(btnSound, button("Calibra 1 m") { calibrate() }, button("Azzera freccia") { startTracking() }))
            row.addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(row)
    }

    private fun search(s: Source) {
        targetId = s.id
        flashUntil = 0L
        // La ricerca "classica" occupa la stessa radio delle scansioni BLE: ora serve tutta al bersaglio.
        if (s.radio != Radio.CLASSIC) runCatching { btAdapter?.cancelDiscovery() }
        startTracking()
        applySound()
        showScreens()
        updateSearch(SystemClock.elapsedRealtime(), true)
    }

    private fun backToList() {
        targetId = null
        stopTracking()
        lastSort = 0L
        showScreens()
        refreshList()
    }

    private fun showScreens() {
        listScreen.visibility = if (targetId == null) View.VISIBLE else View.GONE
        searchScreen.visibility = if (targetId == null) View.GONE else View.VISIBLE
    }

    private fun applySound() {
        geiger.muted = !soundOn
        btnSound.text = if (soundOn) "🔊 Suono" else "📳 Solo vibra"
    }

    /** Metti il dispositivo a 1 m esatto e premi: da lì in poi le distanze sono tarate su di lui. */
    private fun calibrate() {
        val s = targetId?.let { sources[it] } ?: return
        if (SystemClock.elapsedRealtime() - s.lastSeen > s.radio.staleMs) {
            flash("Segnale perso: avvicinati e riprova."); return
        }
        if (s.radio == Radio.WIFI) wifiAt1m = s.filtered else btAt1m = s.filtered
        prefs.edit().putFloat("rssi1m", btAt1m.toFloat()).putFloat("rssi1mWifi", wifiAt1m.toFloat()).apply()
        flash("Calibrato: a 1 m = ${s.filtered.toInt()} dBm.")
    }

    // ------------------------------------------- Passi, direzione, freccia

    private val sensorListener = object : SensorEventListener {
        private val r = FloatArray(9)
        override fun onSensorChanged(e: SensorEvent) {
            val t = e.timestamp / 1_000_000
            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                tracker.onAccel(e.values[0], e.values[1], e.values[2], t, heading)
                return
            }
            SensorManager.getRotationMatrixFromVector(r, e.values)
            heading = headingFromRotation(r)
            arrow.headingRad = heading
            if (trail.isEmpty() || t - trail.last().time >= 100) {
                trail.addLast(Fix(t, tracker.x, tracker.y, heading))
                if (trail.size > 150) trail.removeFirst() // 15 secondi
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
    }

    /** Ricomincia da qui: posizione zero, nessuna misura, freccia da ricalcolare. */
    private fun startTracking() {
        stopTracking()
        locator.reset(); tracker.reset(); trail.clear()
        estimate = null; arrowShown = false; veryClose = false
        val sm = sensors
        // "Game" = giroscopio senza bussola: al chiuso il ferro di banchi e pareti la fa sbagliare,
        // e a me basta sapere di quanto giri, non dov'è il nord.
        // I telefoni più economici non hanno il giroscopio: lì ripiego sulla bussola.
        val rot = sm?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm?.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        val acc = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (rot == null || acc == null) {
            flash("Questo telefono non ha i sensori per la freccia, segui i clic.", 10_000)
        } else {
            sm?.registerListener(sensorListener, rot, SensorManager.SENSOR_DELAY_GAME)
            sm?.registerListener(sensorListener, acc, SensorManager.SENSOR_DELAY_GAME)
        }
        geiger.start()
        val s = targetId?.let { sources[it] }
        log("--- ${s?.let { titleOf(it) }} ${s?.radio} a1m=${s?.let { at1m(it) }}")
    }

    private fun stopTracking() {
        sensors?.unregisterListener(sensorListener)
        geiger.clicksPerSecond = 0.0; geiger.alarm = false
        geiger.stop()
        glyph.off()
        vibrator?.cancel()
    }

    private fun updateSearch(now: Long, estimateNow: Boolean) {
        val s = targetId?.let { sources[it] } ?: return
        val lost = now - s.lastSeen > s.radio.staleMs
        val meters = metersOf(s)
        veryClose = !lost && updateVeryClose(veryClose, meters)
        geiger.clicksPerSecond = if (lost) 0.0 else rssiToClicksPerSecond(s.filtered, at1m(s))
        geiger.alarm = veryClose
        if (!lost) vibrate(now, meters)
        if (veryClose) { glyphBeat = !glyphBeat; glyph.flash(glyphBeat) } else glyph.off()

        if (estimateNow) {
            val e = locator.estimate(tracker.x, tracker.y, at1m(s), now)
            estimate = e?.let { SourceLocator.Estimate(it.bearingRad, trustedConfidence(it.confidence, tracker.steps)) }
            // Isteresi: appare sopra 0,3 e sparisce sotto 0,2, per non lampeggiare
            arrowShown = e != null && locator.poseCount >= 4 && e.confidence > (if (arrowShown) 0.2 else ArrowView.SHOW)
            log("%.1f passi=%d x=%.1f y=%.1f dir=%.0f rssi=%.0f ultima=%d pose=%d freccia=%s sic=%.2f".format(
                now / 1000.0, tracker.steps, tracker.x, tracker.y, Math.toDegrees(heading), s.filtered, s.rssi,
                locator.poseCount, e?.let { "%.0f".format(Math.toDegrees(it.bearingRad)) } ?: "-", e?.confidence ?: 0.0,
            ))
        }
        val e = estimate?.takeIf { arrowShown }
        arrow.bearingRad = e?.bearingRad
        arrow.confidence = e?.confidence ?: 0.0
        arrow.progress = min(tracker.steps / STEPS_NEEDED.toFloat(), locator.poseCount / 5f)
        arrow.veryClose = veryClose
        arrow.lost = lost

        targetText.text = "${iconOf(s)} ${titleOf(s)}"
        val act = s.cls.activity.label.let { if (it.isBlank()) "" else "  $it" }
        distanceText.text = if (lost) "nessun segnale da ${ago(now - s.lastSeen)}"
        else "≈ %.1f m   %d dBm%s".format(meters, s.filtered.toInt(), act)
        distanceText.setTextColor(if (s.cls.activity.inUse) Color.rgb(255, 120, 95) else Color.rgb(90, 255, 140))
        guideText.text = guide(now, s, e, lost)
        gauge.cps = geiger.clicksPerSecond
        gauge.caption = if (lost) "--" else "%.1f m".format(meters)
        gauge.alarm = veryClose
    }

    /**
     * Colpetti sempre più fitti avvicinandosi, poi colpi lunghi e forti quando sei molto vicino.
     * Vanno dichiarati "allarme": senza, Android li tratta come la vibrazione al tocco dello schermo
     * e li scarta in silenzio sui telefoni dove quella è spenta.
     */
    private fun vibrate(now: Long, meters: Double) {
        val every = vibrationPeriodMs(meters, veryClose) ?: return
        if (now - lastVibration < every) return
        lastVibration = now
        val effect = if (veryClose) VibrationEffect.createOneShot(250, 255)
        else VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE)
        vibrator?.vibrate(effect, ALARM_USE)
    }

    private fun guide(now: Long, s: Source, e: SourceLocator.Estimate?, lost: Boolean): String {
        flashText?.takeIf { now < flashUntil }?.let { return it }
        val slowWifi = s.radio == Radio.WIFI && s.id != connectedBssid
        return when {
            lost && slowWifi -> "Aspetto la prossima lettura WiFi (una ogni 30 secondi circa)"
            lost -> "Segnale perso: torna dove lo sentivi"
            veryClose -> "MOLTO VICINO: guarda qui intorno, entro un metro"
            soundOn && audio?.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 -> "Volume a zero: alzalo per sentire i clic"
            e == null && slowWifi -> "WiFi lento: fai qualche passo e aspetta 30 secondi, più volte"
            e == null && tracker.steps < STEPS_NEEDED -> "Cammina: ancora ${STEPS_NEEDED - tracker.steps} passi per la freccia"
            e == null -> "Non è ancora chiaro: svolta di lato e fai altri passi"
            else -> {
                val a = Math.toDegrees(atan2(sin(e.bearingRad - heading), cos(e.bearingRad - heading)))
                val side = if (a > 0) "destra" else "sinistra"
                val where = when {
                    abs(a) < 25 -> "Vai dritto"
                    abs(a) < 70 -> "Un po' a $side"
                    abs(a) < 140 -> "Gira a $side"
                    else -> "È dietro di te: girati"
                }
                if (e.confidence >= ArrowView.LIKELY) where else "Forse: ${where.lowercase()}\n(cammina ancora per esserne sicuro)"
            }
        }
    }

    // ------------------------------------------------- Cuore della logica

    /** Segnale atteso a 1 m: dichiarato dal beacon, oppure quello calibrato per il suo tipo di radio. */
    private fun at1m(s: Source) = s.cls.rssiAt1m?.toDouble() ?: if (s.radio == Radio.WIFI) wifiAt1m else btAt1m

    private fun metersOf(s: Source) = rssiToMeters(s.filtered, at1m(s))

    private fun scoreOf(s: Source) = suspicionScore(s.cls.kind, s.cls.activity, metersOf(s), s.id in roomIds)

    /**
     * Nuova misura. [measuredAt] è quando la radio l'ha presa davvero: Android riconsegna anche
     * letture WiFi vecchie, che messe nel posto dove sei adesso manderebbero la freccia fuori strada.
     */
    private fun onReading(id: String, radio: Radio, name: String, rssi: Int, cls: Classification, measuredAt: Long) {
        if (!isRealRssi(rssi)) return
        val now = SystemClock.elapsedRealtime()
        val s = sources.getOrPut(id) { Source(id, radio, now) }
        if (measuredAt <= s.lastSeen) return
        if (name.isNotBlank()) s.name = name
        if (radio == Radio.CLASSIC && s.radio == Radio.BLE) return // la scala di potenza è diversa
        s.radio = radio
        s.lastSeen = min(measuredAt, now)
        s.merge(cls, now)
        s.rssi = rssi
        s.filtered = s.kalman.update(rssi.toDouble())
        if (id != targetId) return
        val fix = trail.minByOrNull { abs(it.time - measuredAt) } ?: return
        if (abs(fix.time - measuredAt) < 1_000) locator.add(fix.x, fix.y, fix.heading, rssi.toDouble(), now)
    }

    private val ticker = object : Runnable {
        var tick = 0
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (hasPermissions()) keepScanning(now, tick)
            if (targetId != null) {
                relockIfAddressChanged(now)
                updateSearch(now, tick % 2 == 0)
            } else if (tick % 4 == 0) refreshList()
            tick++
            handler.postDelayed(this, 250)
        }
    }

    /**
     * I telefoni cambiano indirizzo Bluetooth ogni ~15 minuti (MAC casuale, per la privacy).
     * Se il bersaglio sparisce e subito compare un dispositivo dello stesso tipo e con
     * segnale simile, è quasi certamente lui: lo riagganciamo (la freccia resta valida).
     */
    private fun relockIfAddressChanged(now: Long) {
        val t = targetId?.let { sources[it] } ?: return
        if (t.radio != Radio.BLE || now - t.lastSeen < 4_000 || t.cls.kind == Kind.OTHER) return
        val c = sources.values.filter {
            it !== t && it.radio == Radio.BLE && it.firstSeen > t.lastSeen - 3_000 && now - it.lastSeen < 2_000 &&
                it.cls.kind == t.cls.kind && it.cls.vendor == t.cls.vendor &&
                abs(it.filtered - t.filtered) < 12
        }.maxByOrNull { it.filtered } ?: return
        targetId = c.id
        flash("Ha cambiato indirizzo Bluetooth: riagganciato", 2_500)
    }

    // ---------------------------------------------------------- Scansione

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            lastBleResult = SystemClock.elapsedRealtime()
            val rec = result.scanRecord
            val id = result.device.address
            var name = rec?.deviceName ?: ""
            // Il nome di un dispositivo associato lo sa Android: lo chiedo una volta sola.
            if (name.isBlank() && id !in sources) name = runCatching { result.device.name }.getOrNull() ?: ""
            onReading(id, Radio.BLE, name, result.rssi, classifyRecord(rec, name), result.timestampNanos / 1_000_000)
        }
        override fun onScanFailed(errorCode: Int) = flash("Scansione Bluetooth fallita (codice $errorCode).", 8_000)
    }

    private fun classifyRecord(rec: ScanRecord?, name: String): Classification {
        if (rec == null) return BleClassifier.classifyByName(name) ?: Classification(Kind.OTHER, "")
        val manu = HashMap<Int, ByteArray>()
        rec.manufacturerSpecificData?.let { sa -> for (i in 0 until sa.size()) manu[sa.keyAt(i)] = sa.valueAt(i) }
        val svc = HashMap<Int, ByteArray>()
        rec.serviceData?.forEach { (uuid, data) -> svc[uuid16(uuid)] = data }
        val uuids = rec.serviceUuids?.map { uuid16(it) } ?: emptyList()
        return BleClassifier.classify(name, manu, svc, uuids)
    }

    private fun uuid16(p: ParcelUuid): Int = ((p.uuid.mostSignificantBits ushr 32) and 0xFFFFL).toInt()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> readWifiResults()
                BluetoothDevice.ACTION_FOUND -> readClassicDevice(i)
            }
        }
    }

    private fun readWifiResults() {
        wifi?.scanResults?.forEach { r ->
            val ssid = r.SSID.ifBlank { "(rete nascosta)" }
            onReading(r.BSSID, Radio.WIFI, ssid, r.level, BleClassifier.classifyWifi(ssid), r.timestamp / 1000)
        }
    }

    /** Bluetooth "classico": casse, auto, PC e telefoni con la schermata Bluetooth aperta. */
    private fun readClassicDevice(i: Intent) {
        val dev = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
        if (rssi < -120) return
        val name = i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: ""
        val kind = when (dev.bluetoothClass?.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> Kind.PHONE
            BluetoothClass.Device.Major.COMPUTER -> Kind.COMPUTER
            BluetoothClass.Device.Major.AUDIO_VIDEO -> Kind.EARBUDS
            BluetoothClass.Device.Major.WEARABLE -> Kind.WATCH
            else -> Kind.OTHER
        }
        val cls = BleClassifier.classifyByName(name) ?: Classification(kind, "")
        onReading(dev.address, Radio.CLASSIC, name, rssi, cls, SystemClock.elapsedRealtime())
    }

    /** La rete a cui sei connesso si aggiorna ogni 3 s, molto più spesso delle scansioni. */
    private fun pollConnectedWifi() {
        val info = wifi?.connectionInfo
        val bssid = info?.bssid
        connectedBssid = bssid
        if (info == null || bssid == null || bssid == "02:00:00:00:00:00" || info.rssi <= -127) return
        val ssid = info.ssid.trim('"')
        onReading(bssid, Radio.WIFI, ssid, info.rssi, BleClassifier.classifyWifi(ssid), SystemClock.elapsedRealtime())
    }

    private fun startScanning() {
        if (!locationEnabled()) flash("Attiva la Posizione: Android la richiede per le scansioni.", 8_000)
        if (!receiverOn) {
            val f = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).apply { addAction(BluetoothDevice.ACTION_FOUND) }
            // "Exported" perché gli avvisi Bluetooth arrivano da un'altra app di sistema.
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, RECEIVER_EXPORTED) else registerReceiver(receiver, f)
            receiverOn = true
        }
        startBle()
        readWifiResults()
        scanStartedAt = SystemClock.elapsedRealtime()
        lastWifiScan = 0L
        lastDiscovery = scanStartedAt - DISCOVERY_EVERY + 15_000 // prima 15 s di solo BLE, per riempire l'elenco
    }

    private fun startBle() {
        val a = btAdapter
        if (a == null || !a.isEnabled) { bleStartedAt = 0L; flash("Bluetooth spento: vedo solo il WiFi.", 8_000); return }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        a.bluetoothLeScanner?.startScan(null, settings, bleCallback)
        bleStartedAt = SystemClock.elapsedRealtime()
    }

    private fun stopBle() { runCatching { btAdapter?.bluetoothLeScanner?.stopScan(bleCallback) } }

    private fun keepScanning(now: Long, tick: Int) {
        val target = targetId?.let { sources[it] }
        if (tick % 12 == 0) {
            pollConnectedWifi()
            // Bluetooth spento o acceso mentre l'app è aperta
            val on = btAdapter?.isEnabled == true
            if (!on) bleStartedAt = 0L else if (bleStartedAt == 0L) startBle()
        }
        // Android accetta 4 scansioni WiFi ogni 2 minuti: le distribuisco, una ogni 31 s.
        if (now - lastWifiScan > 31_000) { lastWifiScan = now; wifi?.startScan() }
        if (bleStartedAt > 0 && bleScanNeedsRestart(now, bleStartedAt, lastBleResult)) { stopBle(); startBle() }
        val every = when {
            target == null -> DISCOVERY_EVERY
            target.radio == Radio.CLASSIC -> 14_000L
            else -> return
        }
        if (now - lastDiscovery > every && btAdapter?.isEnabled == true) {
            lastDiscovery = now
            runCatching { btAdapter?.startDiscovery() }
        }
    }

    private fun stopScanning() {
        stopBle()
        runCatching { btAdapter?.cancelDiscovery() }
        if (receiverOn) { unregisterReceiver(receiver); receiverOn = false }
    }

    // ---------------------------------------------------------- Permessi

    private fun neededPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.NEARBY_WIFI_DEVICES
        return p.toTypedArray()
    }

    private fun hasPermissions() = neededPermissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun openAppSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun locationEnabled(): Boolean =
        getSystemService(LocationManager::class.java)?.isLocationEnabled ?: true

    // --------------------------------------------------------- Utilità

    private fun titleOf(s: Source) = s.name.ifBlank { s.cls.vendor.ifBlank { "Senza nome" } }

    private fun iconOf(s: Source) = if (s.cls.kind == Kind.OTHER) "🔵" else s.cls.kind.icon

    private fun ago(ms: Long) = max(1, ms / 1000).let { if (it < 60) "$it s" else "${it / 60} min" }

    private fun flash(msg: String, ms: Long = 4_000) {
        flashText = msg
        flashUntil = SystemClock.elapsedRealtime() + ms
    }

    /** Diario delle ultime ricerche, solo nella memoria privata dell'app: serve a capire se la freccia sbaglia. */
    private fun log(line: String) {
        runCatching {
            val f = File(filesDir, "diag.log")
            if (f.length() > 1_000_000) f.delete()
            f.appendText(line + "\n")
        }
    }

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 13f; isAllCaps = false; maxLines = 1
        setPadding(dp(4), paddingTop, dp(4), paddingBottom)
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** Passi prima di aspettarsi una freccia: in simulazione dopo 8–15 l'errore tipico è 40°, dopo 30 è 10°. */
        const val STEPS_NEEDED = 10

        /** La ricerca "classica" dura 12 s e intanto le letture BLE calano da 25 a 5 al secondo (misurato): va usata poco. */
        const val DISCOVERY_EVERY = 120_000L

        val ALARM_USE: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
    }
}
