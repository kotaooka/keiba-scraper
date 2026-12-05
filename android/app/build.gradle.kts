import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt()
val commitSha = (System.getenv("GITHUB_SHA") ?: "local").take(7)
val builtAt: String = ZonedDateTime.now(ZoneId.of("Asia/Tokyo")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

android {
    namespace = "io.github.kotaooka.keiba"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.kotaooka.keiba"
        minSdk = 29
        targetSdk = 34
        versionCode = 1000 + runNumber
        versionName = "0.4.$runNumber"
        buildConfigField("String", "COMMIT", "\"$commitSha\"")
        buildConfigField("String", "BUILT_AT", "\"$builtAt\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
