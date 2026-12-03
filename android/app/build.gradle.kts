import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionCode = providers.gradleProperty("RMUSIC_VERSION_CODE").get().toInt()
val appVersionName = providers.gradleProperty("RMUSIC_VERSION_NAME").get()

// Dirección HTTPS del version.json público del sitio de RMusic (no es secreta). Vacía = actualizador apagado.
// Se define en gradle.properties, en ~/.gradle/gradle.properties o con -PRMUSIC_UPDATE_URL=https://...
val updateUrl = providers.gradleProperty("RMUSIC_UPDATE_URL").orElse("").get().trim().trimEnd('/')
require(updateUrl.isEmpty() || updateUrl.startsWith("https://")) { "RMUSIC_UPDATE_URL debe empezar por https://" }

// Firma de publicación: nunca en el código. Se lee de keystore.properties (ignorado por git)
// o de variables de entorno. El archivo .jks debe vivir FUERA de la carpeta del proyecto.
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    (keystoreProps.getProperty(key) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("storeFile", "RMUSIC_KEYSTORE_PATH")
val releaseStorePassword = signingValue("storePassword", "RMUSIC_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "RMUSIC_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "RMUSIC_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }

android {
    namespace = "com.rmusic.player"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.rmusic.player"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += setOf("armeabi-v7a", "arm64-v8a") }
        buildConfigField("String", "UPDATE_BASE_URL", "\"$updateUrl\"")
    }
    signingConfigs {
        if (hasReleaseSigning) create("release") {
            storeFile = file(releaseStoreFile!!)
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    // Metadatos de dependencias: solo los lee Google Play; fuera de Play no se incluyen.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs {
            // Compress native libraries in standalone APKs (Android extracts on install).
            useLegacyPackaging = true
        }
        // Metadatos que no usa la app y solo dan pistas a quien la analiza.
        resources.excludes += setOf("DebugProbesKt.bin", "META-INF/*.version", "kotlin-tooling-metadata.json")
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk { debugSymbolLevel = "NONE" }
            vcsInfo { include = false }
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            else if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) })
                logger.warn("RMusic: sin keystore.properties ni variables RMUSIC_KEYSTORE_*; la APK de publicación saldrá SIN FIRMAR.")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.antonkarpenko:ffmpeg-kit-full:2.2.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui:1.7.6")
    implementation("androidx.compose.ui:ui-tooling-preview:1.7.6")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.compose.material:material:1.7.6")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling:1.7.6")
}
