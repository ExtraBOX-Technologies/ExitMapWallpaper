import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Optional release signing. Provide either a git-ignored keystore.properties in the repo root
// (storeFile, storePassword, keyAlias, keyPassword) or the EXITMAP_* environment variables used by
// CI. Without either, assembleRelease produces app-release-unsigned.apk.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.canRead()) FileInputStream(file).use { load(it) }
}

fun signingValue(propKey: String, envKey: String): String? =
    keystoreProperties.getProperty(propKey) ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("storeFile", "EXITMAP_KEYSTORE_PATH")
val releaseStorePassword = signingValue("storePassword", "EXITMAP_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "EXITMAP_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "EXITMAP_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { it != null } && rootProject.file(releaseStoreFile!!).canRead()

android {
    namespace = "com.exitmap.app"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.exitmap.app"
        // Shipped builds target Android 12+. For testing on an older phone: ./gradlew -Pexitmap.minSdk=29 assembleDebug
        minSdk = providers.gradleProperty("exitmap.minSdk").orNull?.toInt() ?: 31
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("en")
    }

    // Debug and release lint both run on CI; keep real errors fatal.
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }

    packaging {
        resources {
            excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
        }
    }

    dependenciesInfo {
        // Keep the APK free of the Google Play dependency-metadata signing block.
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    testImplementation(libs.junit4)
    testImplementation(libs.org.json)
}
