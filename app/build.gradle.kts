import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * Release signing settings, read from keystore.properties at the project root
 * (git-ignored; see keystore.properties.example) or, if missing, from
 * environment variables. Without them the release APK is built unsigned.
 */
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(key: String, env: String): String? =
    keystoreProps.getProperty(key) ?: System.getenv(env)

android {
    namespace = "com.yamadayoshi.appblocker"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yamadayoshi.appblocker"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            signingValue("storeFile", "APPBLOCKER_STORE_FILE")?.let { path ->
                // Relative paths are resolved from the project root (e.g. .android/…)
                storeFile = rootProject.file(path.replaceFirst("~", System.getProperty("user.home")))
                storePassword = signingValue("storePassword", "APPBLOCKER_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "APPBLOCKER_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "APPBLOCKER_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed only when the signing settings above are available
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    testImplementation("junit:junit:4.13.2")
}
