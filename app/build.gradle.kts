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
// Version: every CI build gets the next number (0.1.1, 0.1.2, ...). Local builds are 0.1.0.
val buildNumber: Int = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 0
val gitSha: String = (System.getenv("GITHUB_SHA") ?: "local").take(7)
// GitHub repository the app checks for new versions (releases/latest).
val updateRepo: String = System.getenv("UPDATE_REPO")?.takeIf { it.isNotBlank() } ?: "backuppppy/direct-link-app"
val sentryDsn: String = (localProps.getProperty("sentry.dsn") ?: System.getenv("SENTRY_DSN") ?: "").trim()

// Fixed signing key, so every new APK installs over the old one as an update.
// CI decodes it from repository secrets; it is never stored in the repo.
val keystorePath: String? = System.getenv("RELEASE_KEYSTORE_FILE")?.takeIf { file(it).exists() }

android {
    namespace = "com.directlink.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.directlink.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 1 + buildNumber
        versionName = "0.1.$buildNumber"
        buildConfigField("int", "BUILD_NUMBER", buildNumber.toString())
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        manifestPlaceholders["sentryDsn"] = sentryDsn
        ndk {
            // Xiaomi/most modern phones are 64-bit ARM. Add "armeabi-v7a" for old phones.
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("fixed") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: "directlink"
                keyPassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (keystorePath != null) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("fixed")
        }
    }

    buildFeatures {
        buildConfig = true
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
