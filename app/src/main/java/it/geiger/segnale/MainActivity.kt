package it.geiger.segnale

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class MainActivity : Activity() {

    private enum class Mode { BLUETOOTH, WIFI }

    private class Source(val id: String, var name: String, var rssi: Int, var lastSeen: Long)

    private val sources = HashMap<String, Source>()
    private var shownIds = listOf<String>()
    private var mode = Mode.BLUETOOTH
    private var targetId: String? = null
    private var smoothedRssi: Double? = null
    private var soundOn = true

    private val geiger = GeigerEngine()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var btnBt: Button
    private lateinit var btnWifi: Button
    private lateinit var btnSound: Button
    private lateinit var targetText: TextView
    private lateinit var rssiText: TextView
    private lateinit var meter: ProgressBar
    private lateinit var hintText: TextView
    private lateinit var adapter: ArrayAdapter<String>

    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java) }
    private val btAdapter by lazy { getSystemService(BluetoothManager::class.java)?.adapter }

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(8))
            setBackgroundColor(Color.rgb(16, 20, 24))
        }
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnBt = Button(this).apply { text = "Bluetooth"; setOnClickListener { switchMode(Mode.BLUETOOTH) } }
        btnWifi = Button(this).apply { text = "WiFi"; setOnClickListener { switchMode(Mode.WIFI) } }
        modeRow.addView(btnBt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        modeRow.addView(btnWifi, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(modeRow)

        targetText = TextView(this).apply {
            textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        rssiText = TextView(this).apply {
            textSize = 64f; setTextColor(Color.rgb(80, 255, 120)); gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
        }
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; scaleY = 4f
        }
        hintText = TextView(this).apply {
            textSize = 13f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        }
        btnSound = Button(this).apply { setOnClickListener { toggleSound() } }
        val listTitle = TextView(this).apply {
            text = "Tocca una fonte per seguirla:"; setTextColor(Color.GRAY)
            setPadding(0, dp(8), 0, 0)
        }
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> selectTarget(shownIds.getOrNull(pos)) }
        }

        root.addView(targetText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(rssiText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(meter, LinearLayout.LayoutParams(MATCH_PARENT, dp(24)))
        root.addView(hintText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(btnSound, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(listTitle)
        root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) startScanning() else requestPermissions(neededPermissions(), 1)
        if (soundOn) geiger.start()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        stopScanning()
        geiger.stop()
        handler.removeCallbacks(ticker)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasPermissions()) startScanning()
        else hintText.text = "Servono i permessi Bluetooth/WiFi/posizione per funzionare."
    }

    private fun switchMode(m: Mode) {
        if (m == mode) return
        stopScanning()
        mode = m
        sources.clear(); selectTarget(null)
        if (hasPermissions()) startScanning()
        refreshUi()
    }

    private fun selectTarget(id: String?) {
        targetId = id
        smoothedRssi = null
        geiger.clicksPerSecond = 0.0
        refreshUi()
    }

    private fun toggleSound() {
        soundOn = !soundOn
        if (soundOn) geiger.start() else geiger.stop()
        refreshUi()
    }

    // ------------------------------------------------- Cuore della logica

    /** Nuova misura per una fonte. Se è il bersaglio, aggiorna il "Geiger". */
    private fun onReading(id: String, name: String, rssi: Int) {
        val now = System.currentTimeMillis()
        val s = sources.getOrPut(id) { Source(id, name, rssi, now) }
        if (name.isNotBlank()) s.name = name
        s.rssi = rssi; s.lastSeen = now

        if (id == targetId) {
            // L'RSSI è molto "ballerino": media mobile esponenziale per stabilizzarlo.
            val prev = smoothedRssi
            val sm = if (prev == null) rssi.toDouble() else prev + 0.3 * (rssi - prev)
            smoothedRssi = sm
            geiger.clicksPerSecond = rssiToClicksPerSecond(sm)
            showTarget(s, sm)
        }
    }

    /** Ogni ~0,7 s: aggiorna lista, toglie fonti sparite, interroga il WiFi connesso. */
    private val ticker = object : Runnable {
        var tick = 0
        override fun run() {
            val now = System.currentTimeMillis()
            sources.values.removeAll { now - it.lastSeen > 20_000 && it.id != targetId }
            if (mode == Mode.WIFI) {
                pollConnectedWifi()
                if (tick % 6 == 0) wifi?.startScan()
            }
            val t = targetId?.let { sources[it] }
            if (t != null && now - t.lastSeen > 5_000) {
                geiger.clicksPerSecond = 0.0
                rssiText.text = "---"
                hintText.text = "Segnale perso… muoviti lentamente."
            }
            refreshList()
            tick++
            handler.postDelayed(this, 700)
        }
    }

    // ---------------------------------------------------------- Scansione

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: ""
            runOnUiThread { onReading(result.device.address, name, result.rssi) }
        }
        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { hintText.text = "Scansione Bluetooth fallita (codice $errorCode)." }
        }
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            wifi?.scanResults?.forEach { r ->
                val ssid = r.SSID.ifBlank { "(rete nascosta)" }
                onReading(r.BSSID, ssid, r.level)
            }
        }
    }
    private var wifiReceiverOn = false

    /** La rete a cui sei connesso si aggiorna molto più spesso delle scansioni. */
    private fun pollConnectedWifi() {
        val info = wifi?.connectionInfo ?: return
        val bssid = info.bssid ?: return
        if (bssid == "02:00:00:00:00:00" || info.rssi <= -127) return
        onReading(bssid, info.ssid.trim('"') + " (connessa)", info.rssi)
    }

    private fun startScanning() {
        if (!locationEnabled()) hintText.text = "Attiva la Posizione/GPS: Android la richiede per le scansioni."
        when (mode) {
            Mode.BLUETOOTH -> {
                val a = btAdapter
                if (a == null || !a.isEnabled) { hintText.text = "Attiva il Bluetooth."; return }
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

    private fun showTarget(s: Source, sm: Double) {
        targetText.text = s.name.ifBlank { s.id }
        rssiText.text = "${sm.toInt()} dBm"
        meter.progress = rssiToPercent(sm)
        hintText.text = "%.1f clic/s".format(geiger.clicksPerSecond)
    }

    private fun refreshList() {
        val sorted = sources.values.sortedByDescending { it.rssi }
        shownIds = sorted.map { it.id }
        adapter.clear()
        adapter.addAll(sorted.map {
            val mark = if (it.id == targetId) "▶ " else ""
            "$mark${it.name.ifBlank { "(senza nome)" }}   ${it.rssi} dBm\n${it.id}"
        })
    }

    private fun refreshUi() {
        btnBt.alpha = if (mode == Mode.BLUETOOTH) 1f else 0.5f
        btnWifi.alpha = if (mode == Mode.WIFI) 1f else 0.5f
        btnSound.text = if (soundOn) "🔊 Suono ON" else "🔇 Suono OFF"
        if (targetId == null) {
            targetText.text = "Nessuna fonte selezionata"
            rssiText.text = "---"
            meter.progress = 0
            hintText.text = if (mode == Mode.WIFI)
                "Le reti WiFi si aggiornano lentamente (limite Android). La rete connessa è la più veloce."
            else "Scegli un dispositivo Bluetooth dalla lista."
        }
        refreshList()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
