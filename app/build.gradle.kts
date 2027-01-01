import org.gradle.api.GradleException
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val envKeystoreFile = System.getenv("HEARTH_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val envKeystorePassword = System.getenv("HEARTH_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val envKeyAlias = System.getenv("HEARTH_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val envKeyPassword = System.getenv("HEARTH_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val anyEnvSigning = listOf(envKeystoreFile, envKeystorePassword, envKeyAlias, envKeyPassword).any { it != null }
val allEnvSigning = listOf(envKeystoreFile, envKeystorePassword, envKeyAlias, envKeyPassword).all { it != null }
if (anyEnvSigning && !allEnvSigning) {
    throw GradleException("Incomplete HEARTH_* signing environment variables; set all four or none.")
}

val releaseSigningPropsFile = rootProject.file("signing/signing.properties")
val releaseSigningProps = Properties().apply {
    if (!allEnvSigning && releaseSigningPropsFile.exists()) {
        releaseSigningPropsFile.inputStream().use(::load)
    }
}
val hasLocalSigning = !allEnvSigning && releaseSigningPropsFile.exists()
val isReleaseTaskRequested = gradle.startParameter.taskNames.any {
    it.contains("Release", ignoreCase = true)
}
if (isReleaseTaskRequested && !allEnvSigning && !hasLocalSigning) {
    throw GradleException("Missing HEARTH_* signing env vars or signing/signing.properties required for release signing.")
}

android {
    namespace = "com.dev.hearth"
    compileSdk = 37

    val baseVersion = "1.0.1"
    val overrideVersionName = System.getenv("APP_VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() }
    val overrideVersionCode = System.getenv("APP_VERSION_CODE")?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    defaultConfig {
        applicationId = "com.dev.hearth"
        minSdk = 26
        targetSdk = 35
        versionCode = overrideVersionCode ?: 3
        versionName = overrideVersionName ?: baseVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += listOf("en", "id")
    }

    signingConfigs {
        if (allEnvSigning) {
            create("release") {
                storeFile = file(envKeystoreFile!!)
                storePassword = envKeystorePassword
                keyAlias = envKeyAlias
                keyPassword = envKeyPassword
            }
        } else if (hasLocalSigning) {
            create("release") {
                val storeName = releaseSigningProps.getProperty("storeFile").orEmpty()
                storeFile = rootProject.file("signing/$storeName")
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        disable += setOf(
            "GradleDependency",
            "AndroidGradlePluginVersion",
            "NewerVersionAvailable",
            "OldTargetApi",
        )
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.biometric:biometric:1.4.0")

    // Pure-Java SSH client + BouncyCastle lightweight API for Ed25519/Curve25519 OpenSSH keys on Android.
    implementation("com.github.mwiede:jsch:2.28.7")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    testImplementation("junit:junit:4.13.2")
}
