plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Read from the environment only, never printed (see the signing configs below).
val releaseKey = listOf("RELEASE_KEYSTORE_FILE", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")
    .associateWith { System.getenv(it) }

android {
    namespace = "com.ielali.simpletv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ielali.simpletv"
        minSdk = 24
        targetSdk = 35
        // CI stamps each build with its run number so the config page shows which build is installed
        // and every new APK installs over the previous one.
        val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
        // Where the config page is served (plan Q2 in issue #4): see PageAddress. Debug overrides both
        // so a debug install beside the release one on the same TV does not fight it for either.
        buildConfigField("int", "CONFIG_PORT", "8080")
        buildConfigField("String", "PAGE_NAME", "\"telly\"")
    }

    signingConfigs {
        // One shared debug key, committed, so APKs from any CI run or laptop upgrade each other
        // instead of failing with a signature mismatch. Not a release key: see docs/BACKLOG.md.
        create("shared") {
            storeFile = file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // The release key lives only in CI's secrets (docs/DEPLOYMENT.md). Without all four variables,
        // as on a laptop or a fork's pull request, release builds are left unsigned and still build.
        if (releaseKey.values.all { !it.isNullOrBlank() }) {
            create("release") {
                storeFile = file(releaseKey.getValue("RELEASE_KEYSTORE_FILE")!!)
                storePassword = releaseKey["RELEASE_STORE_PASSWORD"]
                keyAlias = releaseKey["RELEASE_KEY_ALIAS"]
                keyPassword = releaseKey["RELEASE_KEY_PASSWORD"]
            }
        }
    }

    // ADR-033: sideload carries the home guard (an accessibility service and WRITE_SECURE_SETTINGS,
    // granted over adb); play leaves both out. Everything else is shared through src/main.
    flavorDimensions += "distribution"
    productFlavors {
        create("sideload") {
            dimension = "distribution"
        }
        create("play") {
            dimension = "distribution"
        }
    }

    buildTypes {
        debug {
            // com.ielali.simpletv.debug installs beside the release app instead of over it, so a
            // laptop build never has to replace a TV's release install. Its label is in src/debug/res.
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("shared")
            buildConfigField("int", "CONFIG_PORT", "8081")
            buildConfigField("String", "PAGE_NAME", "\"telly-debug\"")
        }
        // One-off, to move a TV off a pre-M1 install (docs/DEPLOYMENT.md): debug-signed builds were
        // installed as com.ielali.simpletv, which neither the .debug app nor the release key can
        // update. This build is that package with that key, so it installs over such a TV, keeps its
        // data, and lets the page export it before the TV switches to the release build.
        create("move") {
            initWith(getByName("debug"))
            applicationIdSuffix = null
            signingConfig = signingConfigs.getByName("shared")
            matchingFallbacks += "debug"
            buildConfigField("int", "CONFIG_PORT", "8080")
            buildConfigField("String", "PAGE_NAME", "\"telly\"")
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    sourceSets["main"].kotlin.srcDirs("src/main/kotlin")
    sourceSets["test"].kotlin.srcDirs("src/test/kotlin")
    for (flavour in listOf("sideload", "play")) {
        sourceSets[flavour].kotlin.srcDirs("src/$flavour/kotlin")
        sourceSets["test" + flavour.replaceFirstChar { it.uppercase() }].kotlin.srcDirs("src/test${flavour.replaceFirstChar { it.uppercase() }}/kotlin")
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/INDEX.LIST",
            "META-INF/io.netty.versions.properties",
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
        )
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// The move build exists for the sideload TVs installed before M1; play never had such installs.
androidComponents {
    beforeVariants(selector().withBuildType("move").withFlavor("distribution" to "play")) { it.enable = false }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    // Full mode's screens only (ADR-034); Simple mode's stay on plain Compose and Material3.
    implementation(libs.tv.material)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.runtime.compose)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.ui)
    implementation(libs.coil.compose)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)

    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The cache database's SQLite built for the computer running the tests.
    testImplementation(libs.sqlite.bundled.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
