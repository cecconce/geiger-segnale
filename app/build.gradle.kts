import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma fissa: la prepara la GitHub Action dai segreti del repository. Chi compila senza la chiave
// ottiene comunque l'APK di debug, firmato con una chiave provvisoria.
val keystorePath: String? = System.getenv("GEIGER_KEYSTORE")

// Kit delle luci Glyph di Nothing. La licenza non permette di ridistribuirlo, quindi non sta nel
// repository: si scarica dalla fonte ufficiale (versione fissa) e se ne controlla l'impronta.
val glyphKit = file("libs/glyph-matrix-sdk-2.0.aar")
if (!glyphKit.exists()) {
    val bytes = URI(
        "https://raw.githubusercontent.com/Nothing-Developer-Programme/GlyphMatrix-Developer-Kit/" +
            "999b1143a6bff0dd79db11d21b92c15c56a346b1/glyph-matrix-sdk-2.0.aar"
    ).toURL().readBytes()
    val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    check(sha == "be00ee9cd7115f6b11984c6e31fe98e298fb726940d1555063610685ef3bbf29") { "Kit Glyph inatteso: $sha" }
    glyphKit.parentFile.mkdirs()
    glyphKit.writeBytes(bytes)
}

android {
    namespace = "it.geiger.segnale"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.geiger.segnale"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "3.5"
    }
    if (keystorePath != null) {
        signingConfigs.create("fissa") {
            storeFile = file(keystorePath)
            storeType = "PKCS12"
            storePassword = System.getenv("GEIGER_KEYSTORE_PASSWORD")
            keyAlias = "geiger"
            keyPassword = System.getenv("GEIGER_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        // Stessa firma per entrambe: si installano una sopra l'altra senza perdere la calibrazione.
        signingConfigs.findByName("fissa")?.let { fissa ->
            getByName("debug") { signingConfig = fissa }
            getByName("release") { signingConfig = fissa }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(files(glyphKit))
    testImplementation("junit:junit:4.13.2")
}
