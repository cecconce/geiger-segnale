plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.geiger.segnale"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.geiger.segnale"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "2.0-radar"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
