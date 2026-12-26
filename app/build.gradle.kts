plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma fissa: la prepara la GitHub Action dai segreti del repository. Chi compila senza la chiave
// ottiene comunque l'APK di debug, firmato con una chiave provvisoria.
val keystorePath: String? = System.getenv("GEIGER_KEYSTORE")

android {
    namespace = "it.geiger.segnale"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.geiger.segnale"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "3.3"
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
    testImplementation("junit:junit:4.13.2")
}
