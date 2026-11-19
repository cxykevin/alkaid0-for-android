import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Single source of truth for the alkaid0 server version shipped in the APK.
// toolchain/build-rootfs.sh reads the same file and downloads that release tag.
val alkaid0Version = rootProject.file("toolchain/alkaid0.version").readText().trim()
require(alkaid0Version.matches(Regex("""\d+\.\d+\.\d+([.-][0-9A-Za-z.-]+)?"""))) {
    "toolchain/alkaid0.version contains an invalid alkaid0 version: '$alkaid0Version'"
}

// CI may override the product version on tag builds (v1.2.3 -> APP_VERSION_NAME=1.2.3).
val appVersionName = System.getenv("APP_VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "0.1.0"
val appVersionCode = System.getenv("APP_VERSION_CODE")?.toIntOrNull() ?: 1

// Release signing is optional: provide the four environment variables to get a
// properly signed release; otherwise the debug key is used so that
// `assembleRelease` still works out of the box for local testing.
val releaseKeystore = System.getenv("ANDROID_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val releaseSigningReady = releaseKeystore != null &&
    !System.getenv("ANDROID_KEYSTORE_PASSWORD").isNullOrEmpty() &&
    !System.getenv("ANDROID_KEY_ALIAS").isNullOrEmpty() &&
    !System.getenv("ANDROID_KEY_PASSWORD").isNullOrEmpty()

android {
    namespace = "top.cxykevin.alkaid0.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "top.cxykevin.alkaid0.android"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        // The bundled rootfs assets are produced per ABI by toolchain/build-rootfs.sh;
        // the proot binaries come from toolchain/fetch-proot.sh.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        buildConfigField("String", "ALKAID0_VERSION", "\"$alkaid0Version\"")
        buildConfigField("String", "ALPINE_VERSION", "\"3.24\"")
        buildConfigField("String", "PYTHON_VERSION", "\"3.14\"")
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(requireNotNull(releaseKeystore))
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Use the CI-provided release key when available; otherwise keep the
            // debug key so `assembleRelease` remains usable for local testing.
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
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

    androidResources {
        // Rootfs archives are already gzip-compressed; re-compressing them in the
        // APK wastes build time and makes extraction slower. The asset extension
        // must stay ".rootfs" because AGP gunzips any asset ending in ".gz".
        noCompress += listOf("rootfs")
    }

    packaging {
        // proot / loader must be extracted to nativeLibraryDir: on API 29+ the app may
        // only exec files from that directory (W^X), never from its writable data dir.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
            )
        }
    }

    lint {
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
