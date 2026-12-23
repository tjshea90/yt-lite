plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val appVersion = providers.gradleProperty("app.version").get()
// versionCode = seconds from 2025-01-01 to the newest commit: every build is newer than the one before it, so each installs over the last,
// and a squash-merge or a rebase cannot make it smaller (a commit COUNT could, and Android refuses a lower versionCode as a downgrade).
// Fits an Int until 2093. app.versionCode in gradle.properties is only the fallback for a source tarball with no git.
val appVersionCode = runCatching {
    providers.exec { commandLine("git", "log", "-1", "--format=%ct", "HEAD"); isIgnoreExitValue = true }
        .standardOutput.asText.get().trim().toLong().minus(1_735_689_600L).toInt()
}.getOrNull()?.takeIf { it > 0 } ?: providers.gradleProperty("app.versionCode").get().toInt()
val okHttpVersion = providers.gradleProperty("okhttp.version").get()

android {
    namespace = "app.ytlite.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.tjshea90.ytlite"
        // Android 10 (Go edition) tablet: MediaTek MT8168, 2 GB, 32-bit ARM
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        manifestPlaceholders["appLabel"] = "YT Lite"
        // the tablet is 32-bit: nothing else ships. -Pabi=all keeps every ABI (to try the APK on an emulator or a phone)
        if (findProperty("abi") != "all") ndk.abiFilters += "armeabi-v7a"
    }
    // English only: the libraries bring dozens of translations of their own strings
    androidResources.localeFilters.add("en")

    // The shared code (engine, library, screens) is compiled into this module as plain sources.
    sourceSets["main"].java.srcDirs("src/main/kotlin", "../common/src", "../common/jvm")
    // the signature / n solver the TV client runs in a hidden WebView (common/ejs)
    sourceSets["main"].assets.srcDirs("../common/ejs")

    signingConfigs {
        // the committed, non-secret key (see CLAUDE.md): every build installs over the previous one
        create("release") {
            storeFile = rootProject.file("signing/ytlite.keystore")
            storePassword = "android"
            keyAlias = "ytlite"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    dependenciesInfo {
        // F-Droid style: no encrypted dependency block in the APK
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = false
    }

    packaging {
        // the Kotlin compiler's own metadata files (kotlin-reflect reads them; this app has no reflection) and the libraries' version stamps
        resources.excludes += setOf("META-INF/*.version", "META-INF/*.kotlin_module", "DebugProbesKt.bin", "kotlin-tooling-metadata.json",
            "kotlin/**.kotlin_builtins")
    }
}

// ./gradlew :android:compileReleaseKotlin -PcomposeReports=1  ->  build/compose_reports + build/compose_metrics: which composables are
// skippable/restartable and which parameters the Compose compiler thinks are unstable (a tool for audits; off in normal builds)
if (providers.gradleProperty("composeReports").isPresent) {
    composeCompiler {
        reportsDestination = layout.buildDirectory.dir("compose_reports")
        metricsDestination = layout.buildDirectory.dir("compose_metrics")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.foundation.layout.ExperimentalLayoutApi")
        // no null-check calls on every parameter and call result: smaller dex, a little less work per call (the app is all Kotlin)
        freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:$okHttpVersion")
    testImplementation("com.squareup.okhttp3:okhttp-tls:$okHttpVersion")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation(platform("org.jetbrains.kotlin:kotlin-bom:2.2.0"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    // already in the app (the baseline profile is installed by it); named here only so that the performance test can ask whether it has been compiled
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    implementation("androidx.media3:media3-exoplayer:1.7.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.7.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.7.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.7.1")
    implementation("androidx.media3:media3-session:1.7.1")
    implementation("androidx.media3:media3-ui:1.7.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:$okHttpVersion")
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("com.squareup.okio:okio:3.10.2")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")
    // QuickJS: runs the link solver where the system WebView is too old for its script (QuickSolver); armeabi-v7a library 0.6 MB
    implementation("io.github.dokar3:quickjs-kt:1.0.5")
}

// Speed profile: Android turns the whole app into machine code when it is installed (see the script and tools/SpeedProfile.java); no library is added.
apply(from = rootProject.file("gradle/speed-profile.gradle"))
