plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
    alias(libs.plugins.ksp)
}

chaquopy {
    defaultConfig {
        // Python runtime bundled in the app; yt-dlp runs fully on-device.
        // Pinned stable build; compatible official engine updates can be staged
        // in Settings and activated on the next app process start.
        version = "3.12"
        providers.gradleProperty("fetchlyBuildPython").orNull?.let { buildPython(it) }
        pip {
            install("yt-dlp==2026.10.26")
            install("packaging==25.0")
            // Enables yt-dlp's pooled HTTP transport. Without it, each
            // metadata request opens another connection and TLS handshake.
            install("requests==2.32.5")
        }
    }
}

val fetchlyProductionBuild = providers.environmentVariable("FETCHLY_PRODUCTION_BUILD").orNull == "true"
fun requiredSigningSecret(name: String): String = providers.environmentVariable(name).orNull
    ?.takeIf { it.isNotBlank() } ?: error("Missing production signing credential: $name")
val fetchlyTestSigningStore = providers.environmentVariable("FETCHLY_TEST_SIGNING_STORE").orNull

android {
    namespace = "com.fetchly.app"
    compileSdk = 35
    // Pin the installed Build-Tools (AGP 8.5.2 would otherwise want 34.0.0).
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.fetchly.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 34
        versionName = "2.4.10"

        // 64-bit only: ffmpeg-kit publishes no 32-bit builds, and without the
        // merge engine a 32-bit device could not download any video at all.

        vectorDrawables { useSupportLibrary = true }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("full") {
            dimension = "edition"
            // Preserve the package ID of existing published Fetchly APKs.
            applicationId = "com.fetchly.app.debug"
            buildConfigField("boolean", "IS_LITE", "false")
            proguardFile("proguard-rules.pro")
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        create("lite") {
            dimension = "edition"
            applicationId = "com.fetchly.app.lite"
            versionNameSuffix = "-lite"
            buildConfigField("boolean", "IS_LITE", "true")
            proguardFile("proguard-lite.pro")
            ndk { abiFilters.clear(); abiFilters += "arm64-v8a" }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    if (fetchlyProductionBuild) {
        signingConfigs.create("production") {
            storeFile = file(requiredSigningSecret("FETCHLY_SIGNING_STORE"))
            storePassword = requiredSigningSecret("FETCHLY_SIGNING_STORE_PASSWORD")
            keyAlias = requiredSigningSecret("FETCHLY_SIGNING_KEY_ALIAS")
            keyPassword = requiredSigningSecret("FETCHLY_SIGNING_KEY_PASSWORD")
        }
    }
    if (fetchlyTestSigningStore != null) {
        signingConfigs.create("test") {
            storeFile = file(fetchlyTestSigningStore)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            if (fetchlyProductionBuild) signingConfig = signingConfigs.getByName("production")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt")
            )
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            signingConfig = signingConfigs.getByName(if (fetchlyTestSigningStore != null) "test" else "debug")
            matchingFallbacks += "release"
        }
        debug {
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            if (fetchlyTestSigningStore != null) signingConfig = signingConfigs.getByName("test")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.activity.compose)
    implementation(libs.splash)

    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.navigation.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.workmanager)
    implementation(libs.datastore)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)

    // On-device merge engine (LGPL-3.0): yt-dlp downloads streams, this muxes them.
    implementation(libs.ffmpeg.kit.full)

    testImplementation(libs.junit)
    testImplementation(libs.json.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
}
