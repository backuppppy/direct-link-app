import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The Sentry DSN is never written in source. It comes from local.properties
// (sentry.dsn=...) or from the SENTRY_DSN environment variable. Empty = Sentry off.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val sentryDsn: String = (localProps.getProperty("sentry.dsn") ?: System.getenv("SENTRY_DSN") ?: "").trim()

android {
    namespace = "com.directlink.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.directlink.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        manifestPlaceholders["sentryDsn"] = sentryDsn
        ndk {
            // Xiaomi/most modern phones are 64-bit ARM. Add "armeabi-v7a" for old phones.
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        // youtubedl-android runs Python from the native library folder,
        // so native libraries must be extracted on install.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.sentry:sentry-android:8.68.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
