package it.geiger.segnale

/** Che tipo di oggetto è una fonte radio. */
enum class Kind(val label: String, val icon: String) {
    PHONE("Telefono", "📱"),
    WATCH("Smartwatch", "⌚"),
    EARBUDS("Auricolari", "🎧"),
    COMPUTER("PC / tablet", "💻"),
    TRACKER("Tracker", "📍"),
    BEACON("Beacon", "📡"),
    WIFI("Rete WiFi", "📶"),
    OTHER("Altro", "·"),
}

/**
 * Cosa sta facendo il dispositivo, quando la sua pubblicità BLE lo rivela.
 * [rank] serve a tenere lo stato più "forte" se lo stesso pacchetto ne contiene più d'uno.
 */
enum class Usage(val label: String, val inUse: Boolean, val rank: Int) {
    UNKNOWN("", false, 0),
    IDLE("schermo spento", false, 1),
    ON_WRIST("al polso", false, 2),
    DRIVING("in auto", false, 2),
    AUDIO("audio a schermo spento", true, 4),
    HANDOFF("APP IN USO", true, 5),
    HOTSPOT("HOTSPOT ATTIVO", true, 5),
    RECENT("SBLOCCATO, IN USO", true, 6),
    SCREEN_ON("SCHERMO ACCESO", true, 7),
    VIDEO("VIDEO IN CORSO", true, 8),
    CALL("IN CHIAMATA", true, 9),
}

data class Classification(
    val kind: Kind,
    val vendor: String,
    val activity: Usage = Usage.UNKNOWN,
    /** RSSI atteso a 1 m, se la fonte lo dichiara (beacon iBeacon/Eddystone). */
    val rssiAt1m: Int? = null,
)

/**
 * Riconosce il tipo di dispositivo dai pacchetti pubblicitari BLE.
 * È codice Kotlin "puro" (niente API Android) così si può provare anche con i test JVM.
 *
 * Fonti dei formati: furiousMAC/continuity (Wireshark dissector per Apple Continuity),
 * specifiche Google Fast Pair / Find Hub, specifica Eddystone.
 */
object BleClassifier {
    const val APPLE = 0x004C
    const val MICROSOFT = 0x0006
    const val SAMSUNG = 0x0075
    const val GOOGLE = 0x00E0
    const val UUID_FAST_PAIR = 0xFE2C
    const val UUID_EDDYSTONE = 0xFEAA

    /**
     * @param manufacturer dati del costruttore: company ID -> byte (senza i 2 byte dell'ID)
     * @param serviceData  service data: UUID a 16 bit -> byte
     */
    fun classify(
        name: String,
        manufacturer: Map<Int, ByteArray>,
        serviceData: Map<Int, ByteArray>,
        serviceUuids: Collection<Int>,
    ): Classification {
        manufacturer[APPLE]?.let { return parseApple(it) }
        serviceData[UUID_EDDYSTONE]?.let { return parseEddystone(it) }
        val byName = classifyByName(name)
        if (byName != null) return byName
        if (manufacturer.containsKey(MICROSOFT)) return Classification(Kind.COMPUTER, "Windows")
        if (manufacturer.containsKey(SAMSUNG)) return Classification(Kind.PHONE, "Samsung (tel/watch/buds)")
        if (serviceData.containsKey(UUID_FAST_PAIR) || UUID_FAST_PAIR in serviceUuids)
            return Classification(Kind.EARBUDS, "Fast Pair (Android)")
        if (manufacturer.containsKey(GOOGLE)) return Classification(Kind.PHONE, "Google")
        return Classification(Kind.OTHER, "")
    }

    /** Apple Continuity: una sequenza di messaggi [tipo, lunghezza, dati...]. */
    private fun parseApple(d: ByteArray): Classification {
        // iBeacon: 02 15 + UUID(16) + major(2) + minor(2) + potenza misurata a 1 m (byte con segno)
        if (d.size >= 23 && u(d[0]) == 0x02 && u(d[1]) == 0x15)
            return Classification(Kind.BEACON, "iBeacon", rssiAt1m = d[22].toInt())

        var kind: Kind? = null
        var vendor = "Apple"
        var act = Usage.UNKNOWN
        var i = 0
        while (i + 1 < d.size) {
            val type = u(d[i])
            val len = u(d[i + 1])
            val p = i + 2
            if (p + len > d.size) break
            when (type) {
                0x10 -> if (len >= 1) { // Nearby Info: i 4 bit bassi del primo byte sono l'"action code"
                    val a = nearbyAction(u(d[p]) and 0x0F)
                    if (a == Usage.ON_WRIST) { kind = Kind.WATCH; vendor = "Apple Watch" }
                    else if (kind == null) { kind = Kind.PHONE; vendor = "iPhone / iPad" }
                    act = stronger(act, a)
                }
                0x0C -> { // Handoff: l'utente sta usando un'app (o ha fatto copia/incolla)
                    if (kind == null) { kind = Kind.PHONE; vendor = "iPhone / iPad / Mac" }
                    act = stronger(act, Usage.HANDOFF)
                }
                0x0E -> { kind = Kind.PHONE; vendor = "iPhone (hotspot)"; act = stronger(act, Usage.HOTSPOT) }
                0x07 -> { kind = Kind.EARBUDS; vendor = "AirPods / Beats" }
                0x0B -> { kind = Kind.WATCH; vendor = "Apple Watch" }
                0x05 -> { // AirDrop: si vede quando il pannello di condivisione è aperto
                    if (kind == null) { kind = Kind.PHONE; vendor = "Apple (AirDrop)" }
                    act = stronger(act, Usage.RECENT)
                }
                0x12 -> if (kind == null) { kind = Kind.TRACKER; vendor = "Find My (AirTag / offline)" }
                0x09, 0x0A -> if (kind == null) { kind = Kind.COMPUTER; vendor = "AirPlay" }
            }
            i = p + len
        }
        return Classification(kind ?: Kind.OTHER, vendor, act)
    }

    /** Tabella degli action code di Nearby Info (furiousMAC/continuity, messages/nearby_info.md). */
    private fun nearbyAction(code: Int): Usage = when (code) {
        0x03 -> Usage.IDLE
        0x05 -> Usage.AUDIO
        0x07 -> Usage.SCREEN_ON
        0x09 -> Usage.VIDEO
        0x0A -> Usage.ON_WRIST
        0x0B -> Usage.RECENT
        0x0D -> Usage.DRIVING
        0x0E -> Usage.CALL
        else -> Usage.UNKNOWN
    }

    /** Eddystone: UID/URL dichiarano la potenza a 0 m; a 1 m si perdono circa 41 dB. */
    private fun parseEddystone(d: ByteArray): Classification {
        if (d.isEmpty()) return Classification(Kind.BEACON, "Eddystone")
        return when (u(d[0])) {
            0x00, 0x10 -> Classification(
                Kind.BEACON, "Eddystone",
                rssiAt1m = if (d.size >= 2) d[1].toInt() - 41 else null,
            )
            0x40, 0x41 -> Classification(Kind.TRACKER, "Find Hub (Android)")
            else -> Classification(Kind.BEACON, "Eddystone")
        }
    }

    private val phoneWords = listOf(
        "iphone", "galaxy s", "galaxy a", "galaxy z", "pixel", "redmi", "xiaomi", "poco",
        "oneplus", "nothing phone", "motorola", "moto g", "oppo", "realme", "huawei", "honor", "vivo",
    )
    private val watchWords = listOf("watch", "band", "amazfit", "garmin", "fitbit")
    private val budsWords = listOf(
        "buds", "airpods", "beats", "jbl", "earbuds", "headphones", "freebuds", "soundcore",
    )
    /** Cuffie Sony: WF-1000XM4, WH-CH720N, WF-C500... ma non le stampanti Epson WF-2950 o WF-C5790. */
    private val sonyBuds = Regex("w[fh]-(1000|c\\d{3}(?!\\d)|ch|sp|xb|h\\d|ls)")
    private val computerWords = listOf("macbook", "laptop", "desktop-", "ipad", "galaxy tab", "surface")
    private val trackerWords = listOf("tile", "airtag", "smarttag")

    fun classifyByName(name: String): Classification? {
        val n = name.lowercase()
        if (n.isBlank()) return null
        return when {
            watchWords.any { it in n } -> Classification(Kind.WATCH, name)
            budsWords.any { it in n } || sonyBuds.containsMatchIn(n) -> Classification(Kind.EARBUDS, name)
            computerWords.any { it in n } -> Classification(Kind.COMPUTER, name)
            trackerWords.any { it in n } -> Classification(Kind.TRACKER, name)
            phoneWords.any { it in n } -> Classification(Kind.PHONE, name)
            else -> null
        }
    }

    private val hotspotWords = phoneWords + listOf("android", "hotspot", "direct-", "nothing", "samsung")

    /** Una rete WiFi col nome di un telefono è quasi sempre un hotspot personale. */
    fun classifyWifi(ssid: String): Classification {
        val n = ssid.lowercase()
        return if (hotspotWords.any { it in n }) Classification(Kind.PHONE, "Hotspot", Usage.HOTSPOT)
        else Classification(Kind.WIFI, "Access point")
    }

    private fun stronger(a: Usage, b: Usage) = if (b.rank > a.rank) b else a
    private fun u(b: Byte) = b.toInt() and 0xFF
}
