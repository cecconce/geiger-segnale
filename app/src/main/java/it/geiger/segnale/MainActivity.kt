package it.geiger.segnale

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.math.abs

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class MainActivity : Activity(), SensorEventListener {

    private enum class Mode { BLUETOOTH, WIFI }

    private companion object { const val DIAG = "GeigerDiag" }

    private class Source(val id: String, now: Long) {
        var name = ""
        var rssi = -100
        val firstSeen = now
        var lastSeen = now
        var cls = Classification(Kind.OTHER, "")
        var activityTime = 0L
        val kalman = RssiKalman()
        var filtered = -100.0
        var readings = 0            // DIAGNOSI
        var readingsAtLastLog = 0   // DIAGNOSI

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

    private val sources = HashMap<String, Source>()
    private var shownIds = listOf<String>()
    private var mode = Mode.BLUETOOTH
    private var targetId: String? = null    // scelto da te (tocco su lista o radar)
    private var followedId: String? = null  // quello che il Geiger segue: il bersaglio o, in AUTO, il più vicino sospetto
    private var soundOn = true
    private var onlySuspects = false
    private var veryClose = false
    private var heading = 0f
    /**
     * Letture per la direzione, per dispositivo *fisico*: gli auricolari usano più indirizzi
     * (uno per auricolare, e cambiano nel tempo) ma hanno lo stesso nome, così il giro non riparte da zero.
     */
    private val bearings = HashMap<String, BearingEstimator>()
    private var followedKey: String? = null
    private var lastVibration = 0L
    private var hintOverride: String? = null
    private var hintUntil = 0L

    private val geiger = GeigerEngine()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("geiger", MODE_PRIVATE) }
    private var rssiAt1m = -60.0
    private var baseline = mutableSetOf<String>()

    private lateinit var btnBt: Button
    private lateinit var btnWifi: Button
    private lateinit var btnFilter: Button
    private lateinit var btnSound: Button
    private lateinit var gauge: GeigerGaugeView
    private lateinit var radar: RadarView
    private lateinit var targetText: TextView
    private lateinit var detailText: TextView
    private lateinit var hintText: TextView
    private lateinit var adapter: ArrayAdapter<String>

    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java) }
    private val btAdapter by lazy { getSystemService(BluetoothManager::class.java)?.adapter }
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Vibrator::class.java)
    }

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        rssiAt1m = prefs.getFloat("rssi1m", -60f).toDouble()
        baseline = prefs.getStringSet("baseline", emptySet())!!.toMutableSet()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(28), dp(10), dp(6))
            setBackgroundColor(Color.rgb(10, 13, 10))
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
            v.setPadding(dp(10), top + dp(4), dp(10), bottom + dp(2))
            insets
        }
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnBt = smallButton("Bluetooth") { switchMode(Mode.BLUETOOTH) }
        btnWifi = smallButton("WiFi") { switchMode(Mode.WIFI) }
        btnFilter = smallButton("") { onlySuspects = !onlySuspects; refreshUi() }
        for (b in listOf(btnBt, btnWifi, btnFilter)) modeRow.addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(modeRow)

        gauge = GeigerGaugeView(this).apply { engine = geiger }
        root.addView(gauge, LinearLayout.LayoutParams(MATCH_PARENT, dp(118)).apply { topMargin = dp(4) })

        radar = RadarView(this).apply { onBlipTap = { selectTarget(it) } }
        root.addView(radar, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1.35f).apply { topMargin = dp(4) })

        targetText = TextView(this).apply {
            textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
        }
        detailText = TextView(this).apply {
            textSize = 14f; setTextColor(Color.rgb(90, 255, 140)); gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE; maxLines = 1
        }
        hintText = TextView(this).apply {
            textSize = 12f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; maxLines = 2
        }
        root.addView(targetText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(detailText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(hintText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnSound = smallButton("") { toggleSound() }
        val btnCal = smallButton("Calibra 1 m") { calibrate() }
        val btnBase = smallButton("Aula vuota") { memorizeRoom() }
        btnBase.setOnLongClickListener { baseline.clear(); saveBaseline(); flash("Aula dimenticata."); true }
        for (b in listOf(btnSound, btnCal, btnBase)) actionRow.addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(actionRow)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> selectTarget(shownIds.getOrNull(pos)) }
        }
        root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) startScanning() else requestPermissions(neededPermissions(), 1)
        geiger.muted = !soundOn
        geiger.start()
        sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        handler.post(ticker)
        openDiag()
    }

    override fun onPause() {
        super.onPause()
        stopScanning()
        geiger.stop()
        sensors?.unregisterListener(this)
        handler.removeCallbacks(ticker)
        try { diagOut?.close() } catch (_: Exception) {}
        diagOut = null
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasPermissions()) startScanning()
        else flash("Servono i permessi Bluetooth/WiFi/posizione per funzionare.", 10_000)
    }

    private fun switchMode(m: Mode) {
        if (m == mode) return
        stopScanning()
        mode = m
        sources.clear(); selectTarget(null)
        if (hasPermissions()) startScanning()
        refreshUi()
    }

    /** Tocco su una fonte: la segui. Ritoccarla torna alla modalità AUTO. */
    private fun selectTarget(id: String?) {
        targetId = if (id != null && id == targetId) null else id
        followedId = targetId
        geiger.clicksPerSecond = 0.0
        refreshUi()
    }

    private fun toggleSound() {
        soundOn = !soundOn
        geiger.muted = !soundOn
        refreshUi()
    }

    /** Metti la fonte seguita a 1 m esatto e premi: da lì in poi le distanze sono tarate su di lei. */
    private fun calibrate() {
        val s = followedId?.let { sources[it] }
        if (s == null || System.currentTimeMillis() - s.lastSeen > 3_000) {
            flash("Scegli una fonte, mettila a 1 m dal telefono e ripremi."); return
        }
        rssiAt1m = s.filtered
        prefs.edit().putFloat("rssi1m", rssiAt1m.toFloat()).apply()
        flash("Calibrato: a 1 m = ${rssiAt1m.toInt()} dBm.")
    }

    /** Da fare ad aula vuota: proiettore, LIM, il tuo telefono... da ora in poi vengono ignorati. */
    private fun memorizeRoom() {
        baseline.addAll(sources.keys)
        saveBaseline()
        flash("Memorizzate ${baseline.size} fonti dell'aula (tieni premuto per azzerare).")
    }

    private fun saveBaseline() {
        prefs.edit().putStringSet("baseline", HashSet(baseline)).apply()
        refreshUi()
    }

    // ------------------------------------------------- Cuore della logica

    private fun metersOf(s: Source) = rssiToMeters(s.filtered, s.cls.rssiAt1m?.toDouble() ?: rssiAt1m)

    private fun scoreOf(s: Source) = suspicionScore(s.cls.kind, s.cls.activity, metersOf(s), s.id in baseline)

    /** Nuova misura per una fonte. */
    private fun onReading(id: String, name: String, rssi: Int, cls: Classification) {
        val now = System.currentTimeMillis()
        val s = sources.getOrPut(id) { Source(id, now) }
        if (name.isNotBlank()) s.name = name
        s.rssi = rssi
        s.lastSeen = now
        s.merge(cls, now)
        s.filtered = s.kalman.update(rssi.toDouble())
        // RSSI grezzo: quello filtrato arriva in ritardo e sposterebbe la direzione
        bearings.getOrPut(keyOf(s)) { BearingEstimator() }.add(heading, rssi.toDouble(), now)
        s.readings++
        if (id == followedId) updateGeiger(s)
        if (keyOf(s) == followedKey) diag("S key=${keyOf(s)} id=${id.takeLast(5)} head=%.1f rssi=$rssi pitch=%.0f".format(heading, pitchDeg))
    }

    // DIAGNOSI: il registro di Android tiene solo 256 KB, quindi scriviamo anche su un file dell'app
    // (si legge con: adb shell run-as it.geiger.segnale cat files/diag.log)
    private var diagOut: java.io.BufferedWriter? = null

    private fun openDiag() {
        val f = java.io.File(filesDir, "diag.log")
        if (f.length() > 3_000_000) f.delete()
        diagOut = java.io.BufferedWriter(java.io.FileWriter(f, true)) // in coda: tiene anche le sessioni precedenti
        diag("=== avvio ${android.os.Build.MODEL} versione ${packageManager.getPackageInfo(packageName, 0).versionName}")
    }

    private fun diag(line: String) {
        Log.d(DIAG, line)
        try { diagOut?.write("${System.currentTimeMillis()} $line\n") } catch (_: Exception) {}
    }

    private fun keyOf(s: Source) = if (s.name.isNotBlank()) "n:${s.name}" else "i:${s.id}"

    private fun estimateOf(s: Source, now: Long) = bearings[keyOf(s)]?.estimate(now)

    /** DIAGNOSI: una riga al secondo sulla fonte seguita. */
    private fun logDiag(now: Long) {
        val f = followedId?.let { sources[it] }
        try { diagOut?.flush() } catch (_: Exception) {}
        if (f == null) { diag("T nessuna fonte seguita, fonti=${sources.size}"); return }
        val rate = f.readings - f.readingsAtLastLog
        f.readingsAtLastLog = f.readings
        diag("T id=${f.id.takeLast(5)} kind=${f.cls.kind} letture/s=$rate filt=%.1f head=%.0f pitch=%.0f roll=%.0f %s auto=%s fonti=%d"
            .format(f.filtered, heading, pitchDeg, rollDeg, bearings[keyOf(f)]?.debug(now) ?: "-",
                targetId == null, sources.size))
    }

    private fun updateGeiger(s: Source) {
        geiger.clicksPerSecond = rssiToClicksPerSecond(s.filtered)
        veryClose = updateVeryClose(veryClose, metersOf(s))
        geiger.alarm = veryClose
    }

    /** Ogni 250 ms: radar, testi, fonti sparite, MAC cambiati, lista. */
    private val ticker = object : Runnable {
        var tick = 0
        override fun run() {
            val now = System.currentTimeMillis()
            sources.values.removeAll { now - it.lastSeen > 25_000 && it.id != targetId }
            if (tick % 20 == 0) {
                val live = sources.values.map { keyOf(it) }.toSet()
                bearings.keys.retainAll(live)
            }
            if (mode == Mode.WIFI) {
                if (tick % 3 == 0) pollConnectedWifi()
                if (tick % 16 == 0) wifi?.startScan()
            }
            relockIfAddressChanged(now)
            chooseFollowed(now)

            val f = followedId?.let { sources[it] }
            if (f != null && now - f.lastSeen < 5_000) updateGeiger(f)
            else { geiger.clicksPerSecond = 0.0; veryClose = false; geiger.alarm = false }

            if (veryClose && now - lastVibration > 450) {
                lastVibration = now
                vibrator?.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            }
            updateRadar(now)
            updateTexts(now)
            if (tick % 4 == 0) { refreshList(); logDiag(now) }
            tick++
            handler.postDelayed(this, 250)
        }
    }

    /**
     * Senza bersaglio scelto, il Geiger segue da solo la fonte sospetta (punteggio ≥ 40) più forte.
     * Cambia solo se un'altra è più forte di almeno 3 dB, per non saltare avanti e indietro.
     */
    private fun chooseFollowed(now: Long) {
        val chosen = targetId
        if (chosen != null) {
            followedId = chosen
            followedKey = sources[chosen]?.let { keyOf(it) }
            return
        }
        val candidates = sources.values.filter { now - it.lastSeen < 5_000 && scoreOf(it) >= 40 }
        val best = candidates.maxByOrNull { it.filtered }
        // "attuale" = la stessa fonte, oppure un altro indirizzo dello stesso dispositivo
        val current = followedId?.let { sources[it] }?.takeIf { it in candidates }
            ?: candidates.filter { keyOf(it) == followedKey }.maxByOrNull { it.filtered }
        val next = when {
            best == null -> null
            current == null -> best
            keyOf(best) == keyOf(current) -> best // stesso dispositivo: la direzione è condivisa
            best.filtered > current.filtered + 3 -> best
            else -> current
        }
        followedId = next?.id
        followedKey = next?.let { keyOf(it) }
    }

    /**
     * I telefoni cambiano indirizzo Bluetooth ogni ~15 minuti (MAC casuale, per la privacy).
     * Se il bersaglio sparisce e subito compare un dispositivo dello stesso tipo e con
     * segnale simile, è quasi certamente lui: lo riagganciamo.
     */
    private fun relockIfAddressChanged(now: Long) {
        val t = targetId?.let { sources[it] } ?: return
        if (now - t.lastSeen < 4_000 || t.cls.kind == Kind.OTHER) return
        val c = sources.values.filter {
            it !== t && it.firstSeen > t.lastSeen - 3_000 && now - it.lastSeen < 2_000 &&
                it.cls.kind == t.cls.kind && it.cls.vendor == t.cls.vendor &&
                abs(it.filtered - t.filtered) < 12
        }.maxByOrNull { it.filtered } ?: return
        targetId = c.id
        followedId = c.id
        flash("L'indirizzo è cambiato (MAC casuale): riagganciato.")
    }

    // ---------------------------------------------------------- Bussola

    private val rotM = FloatArray(9)
    private val orient = FloatArray(3)
    private var pitchDeg = 0f   // DIAGNOSI
    private var rollDeg = 0f    // DIAGNOSI

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rotM, e.values)
        SensorManager.getOrientation(rotM, orient) // solo per il log di diagnosi (inclinazione)
        val az = headingFromRotation(rotM)
        pitchDeg = Math.toDegrees(orient[1].toDouble()).toFloat()
        rollDeg = Math.toDegrees(orient[2].toDouble()).toFloat()
        // media "circolare": passare da 359° a 1° non deve far fare un giro all'indietro
        val diff = ((az - heading + 540f) % 360f) - 180f
        heading = (heading + 0.25f * diff + 360f) % 360f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------------------------------------------------- Scansione

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rec = result.scanRecord
            val name = rec?.deviceName ?: ""
            val cls = classifyRecord(rec, name)
            runOnUiThread { onReading(result.device.address, name, result.rssi, cls) }
        }
        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { flash("Scansione Bluetooth fallita (codice $errorCode).", 8_000) }
        }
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

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            wifi?.scanResults?.forEach { r ->
                val ssid = r.SSID.ifBlank { "(rete nascosta)" }
                onReading(r.BSSID, ssid, r.level, BleClassifier.classifyWifi(ssid))
            }
        }
    }
    private var wifiReceiverOn = false

    /** La rete a cui sei connesso si aggiorna molto più spesso delle scansioni. */
    private fun pollConnectedWifi() {
        val info = wifi?.connectionInfo ?: return
        val bssid = info.bssid ?: return
        if (bssid == "02:00:00:00:00:00" || info.rssi <= -127) return
        val ssid = info.ssid.trim('"')
        onReading(bssid, "$ssid (connessa)", info.rssi, BleClassifier.classifyWifi(ssid))
    }

    private fun startScanning() {
        if (!locationEnabled()) flash("Attiva la Posizione/GPS: Android la richiede per le scansioni.", 8_000)
        when (mode) {
            Mode.BLUETOOTH -> {
                val a = btAdapter
                if (a == null || !a.isEnabled) { flash("Attiva il Bluetooth.", 8_000); return }
                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()
                a.bluetoothLeScanner?.startScan(null, settings, bleCallback)
            }
            Mode.WIFI -> {
                if (!wifiReceiverOn) {
                    registerReceiver(wifiReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
                    wifiReceiverOn = true
                }
                wifi?.startScan()
            }
        }
    }

    private fun stopScanning() {
        try { btAdapter?.bluetoothLeScanner?.stopScan(bleCallback) } catch (_: Exception) {}
        if (wifiReceiverOn) { unregisterReceiver(wifiReceiver); wifiReceiverOn = false }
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

    private fun locationEnabled(): Boolean =
        getSystemService(LocationManager::class.java)?.isLocationEnabled ?: true

    // ------------------------------------------------------------ Display

    private fun displayName(s: Source): String {
        val base = s.name.ifBlank { s.cls.vendor.ifBlank { s.cls.kind.label } }
        return if (mode == Mode.BLUETOOTH) "$base ·${s.id.takeLast(5)}" else base
    }

    private fun updateRadar(now: Long) {
        radar.heading = heading
        radar.veryClose = veryClose
        val f = followedId?.let { sources[it] }
        radar.coverage = f?.let { bearings[keyOf(it)]?.coveredSectors(now) }
        radar.blips = sources.values.filter { now - it.lastSeen < 15_000 }.mapNotNull { s ->
            val sc = scoreOf(s)
            if (onlySuspects && sc < 30 && s.id != targetId) return@mapNotNull null
            val est = estimateOf(s, now)
            RadarView.Blip(
                id = s.id,
                angleDeg = est?.bearingDeg ?: 0f,
                directionKnown = est != null,
                confident = est?.confident ?: false,
                uncertaintyDeg = est?.uncertaintyDeg ?: 0f,
                meters = metersOf(s),
                score = sc,
                label = "${s.cls.kind.icon} ${s.cls.activity.label.ifBlank { s.cls.kind.label }}",
                followed = s.id == followedId,
                selected = s.id == targetId,
                inBaseline = s.id in baseline,
                stale = now - s.lastSeen > 5_000 || est?.held == true,
            )
        }
    }

    private fun updateTexts(now: Long) {
        val f = followedId?.let { sources[it] }
        if (f == null) {
            targetText.text = if (mode == Mode.BLUETOOTH) "AUTO · nessun dispositivo sospetto vicino" else "Nessuna fonte seguita"
            detailText.text = "---"
            gauge.cps = 0.0
            gauge.caption = ""
        } else {
            val auto = targetId == null
            targetText.text = (if (auto) "AUTO ▸ " else "▶ ") + "${f.cls.kind.icon} ${displayName(f)}"
            val m = metersOf(f)
            val act = f.cls.activity.label.let { if (it.isBlank()) "" else "  $it" }
            detailText.text = if (now - f.lastSeen > 5_000) "segnale perso…"
            else "≈%.1f m  %d dBm%s".format(m, f.filtered.toInt(), act)
            detailText.setTextColor(if (f.cls.activity.inUse) Color.rgb(255, 90, 70) else Color.rgb(90, 255, 140))
            gauge.cps = geiger.clicksPerSecond
            gauge.caption = "%.1f m".format(m)
        }
        gauge.alarm = veryClose

        hintText.text = when {
            hintOverride != null && now < hintUntil -> hintOverride
            veryClose -> "MOLTO VICINO: controlla banchi, astucci, tasche e zaini qui intorno."
            f != null && estimateOf(f, now) == null -> {
                val be = bearings[keyOf(f)]
                val done = be?.coveredSectors(now)?.count { it } ?: 0
                val fit = be?.fit(now)
                // DIAGNOSI a schermo: quanto è netta la differenza davanti/dietro rispetto a quella che serve
                val nums = if (fit == null || fit.gapDeg > 200f) ""
                    else "  [differenza davanti/dietro %.1f dB, ne servono %.1f]".format(2 * fit.ampDb, 2 * fit.neededAmpDb)
                if (done < 12) "Per la direzione: telefono davanti al petto, gira piano su te stesso. Giro: $done/12$nums"
                else "Giro completo ma segnale uguale in tutte le direzioni: spostati di qualche passo e rigira.$nums"
            }
            f != null && estimateOf(f, now)?.held == true ->
                "Freccia dell'ultimo giro (sbiadita): seguila, e rifai un giro per aggiornarla."
            f != null && estimateOf(f, now)?.confident == false ->
                "Freccia PROBABILE (vuota): vai da quella parte e rifai un giro per confermarla."
            f != null -> "La freccia indica la fonte: girati finché punta in alto, poi cammina dritto. Più clic = più vicino."
            mode == Mode.WIFI -> "Le reti WiFi si aggiornano lentamente (limite Android). Cerca gli hotspot dei telefoni."
            else -> "Cammina tra i banchi: il Geiger segue da solo il dispositivo sospetto più vicino."
        }
    }

    private fun refreshList() {
        val now = System.currentTimeMillis()
        val sorted = sources.values
            .filter { !onlySuspects || scoreOf(it) >= 30 || it.id == targetId }
            .sortedWith(compareByDescending<Source> { scoreOf(it) }.thenByDescending { it.filtered })
        shownIds = sorted.map { it.id }
        adapter.clear()
        adapter.addAll(sorted.map { s ->
            val mark = when (s.id) { targetId -> "▶ "; followedId -> "◎ "; else -> "" }
            val act = s.cls.activity.label.let { if (it.isBlank()) "" else " · $it" }
            val room = if (s.id in baseline) "  (aula)" else ""
            val age = if (now - s.lastSeen > 5_000) "  (non più visto)" else ""
            "$mark${s.cls.kind.icon} ${displayName(s)}$act$room\n" +
                "≈%.1f m · %d dBm · sospetto %d%s".format(metersOf(s), s.filtered.toInt(), scoreOf(s), age)
        })
    }

    private fun refreshUi() {
        btnBt.alpha = if (mode == Mode.BLUETOOTH) 1f else 0.5f
        btnWifi.alpha = if (mode == Mode.WIFI) 1f else 0.5f
        btnFilter.text = if (onlySuspects) "Solo sospetti ✓" else "Tutti"
        btnSound.text = if (soundOn) "🔊 Suono" else "📳 Solo vibra"
        refreshList()
    }

    private fun flash(msg: String, ms: Long = 4_000) {
        hintOverride = msg
        hintUntil = System.currentTimeMillis() + ms
        if (::hintText.isInitialized) hintText.text = msg
    }

    private fun smallButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 12f; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
