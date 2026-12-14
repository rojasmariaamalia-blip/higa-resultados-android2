plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.higa.resultados"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.higa.resultados"
        minSdk = 29 // Android 10: hace falta para guardar en Descargas sin permisos extra
        targetSdk = 35
        versionCode = 14
        versionName = "2.9.3"
    }

    // Clave fija para firmar la app: así cada versión nueva se instala encima de la
    // anterior, sin desinstalar (y sin perder usuario, contraseña ni mail guardados),
    // la compile quien la compile. Es una clave de prueba con la contraseña estándar
    // de Android; no sirve para publicar en Google Play.
    signingConfigs {
        getByName("debug") {
            storeFile = file("firma-higa.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}
