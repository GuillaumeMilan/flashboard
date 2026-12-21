import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.pwall"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.syziel.flashboard"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.3.1-dev2"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Deux clés fixes, gardées dans keystore/ avec leur mot de passe (keystore.properties), hors du dépôt : sans elles
    // chaque build serait signé par une clé jetable, et Android refuserait la mise à jour (« App not installed »).
    // Quand elles manquent (F-Droid, clone neuf), le release sort non signé et le debug prend la clé d'Android.
    val keys = Properties().apply { rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    val debugKey = rootProject.file("keystore/flashboard-debug.jks").takeIf { it.exists() && keys.containsKey("password") }
    val releaseKey = rootProject.file("keystore/flashboard-release.jks").takeIf { it.exists() && keys.containsKey("password") }
    signingConfigs {
        if (debugKey != null) getByName("debug") {
            storeFile = debugKey
            storePassword = keys.getProperty("password")
            keyAlias = "flashboard"
            keyPassword = keys.getProperty("password")
        }
        if (releaseKey != null) create("release") {
            storeFile = releaseKey
            storePassword = keys.getProperty("password")
            keyAlias = "flashboard"
            keyPassword = keys.getProperty("password")
        }
    }
    // Deux applications distinctes, installables côte à côte : Flashboard et Flashboard Debug (suffixe .debug).
    buildTypes {
        getByName("release") {
            if (releaseKey != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            manifestPlaceholders["appLabel"] = "Flashboard"
        }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "Flashboard Debug"
        }
    }
    buildFeatures { buildConfig = true }
    // Bloc chiffré que seul Google Play sait lire : F-Droid le refuse.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "onnx" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
