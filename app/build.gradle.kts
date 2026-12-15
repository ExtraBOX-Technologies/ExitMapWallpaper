import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Release signing comes from a git-ignored keystore.properties in the repo root (storeFile, storePassword,
// keyAlias, keyPassword). The release workflow writes it from the SIGNING_* repository secrets. Without it,
// assembleRelease produces app-release-unsigned.apk.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.canRead()) FileInputStream(file).use { load(it) }
}
val releaseStoreFile: String? = keystoreProperties.getProperty("storeFile")
val hasReleaseSigning = releaseStoreFile != null && rootProject.file(releaseStoreFile).canRead()

android {
    namespace = "tech.extrabox.exitmapwallpaper"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "tech.extrabox.exitmapwallpaper"
        // Shipped builds target Android 12+. For testing on an older phone: ./gradlew -Pexitmapwallpaper.minSdk=29 assembleDebug
        minSdk = providers.gradleProperty("exitmapwallpaper.minSdk").orNull?.toInt() ?: 31
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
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
            applicationIdSuffix = ".dev"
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
