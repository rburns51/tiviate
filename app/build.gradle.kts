import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
    namespace = "app.tiviate"
    compileSdk = 36

    // Google Play builds (-Pplay) are TVphile: the same code under Play's own name, icon (src/play/res) and package
    // (com.amitdevstudio.couchwave, kept from its first name, Couchwave TV), targeting Android 16 as new Play apps must.
    val play = project.hasProperty("play")
    // Sedate TV builds (-Psedate): Robert's fork under its own ID, name, icon and key. See the block after buildTypes.
    val sedate = project.hasProperty("sedate")
    require(!(sedate && play)) { "-Psedate and -Pplay are different apps; pick one" }
    defaultConfig {
        applicationId = if (play) "com.amitdevstudio.couchwave" else "app.tiviate"
        minSdk = 24
        targetSdk = if (play) 36 else 35
        versionCode = 58
        versionName = if (play) "1.3.0" else "0.9.7"
        resValue("string", "app_name", if (play) "TVphile" else "Tiviate")
        testInstrumentationRunner = "app.tiviate.TiviateTestRunner"
        // Each instrumented test runs in a fresh process with cleared app data.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        // F-Droid builds (-Pfdroid) leave updates to F-Droid: no GitHub check and no install permission.
        // Google Play builds leave them to Play, and also go without donation links and starting with the TV.
        buildConfigField("boolean", "SELF_UPDATE", (!project.hasProperty("fdroid") && !play).toString())
        buildConfigField("boolean", "PLAY", play.toString())
        buildConfigField("boolean", "SEDATE", sedate.toString())
        // A private build bakes its account server in (-Pserver=https://tv.example.com); the public build has none.
        val accountServer = ((findProperty("server") as String?) ?: "").trim().trimEnd('/')
        require(accountServer.isEmpty() || accountServer.startsWith("https://") || accountServer.startsWith("http://")) { "-Pserver must start with https:// (or http:// for a test server)" }
        buildConfigField("String", "ACCOUNT_SERVER", "\"" + accountServer.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        // Recordings in Google Drive: the build's own Google OAuth client ("TVs and Limited Input devices"), so viewers
        // only scan a QR code. Empty in plain builds and in the repository; Sedate TV reads it from outside it (below).
        buildConfigField("String", "GOOGLE_TV_CLIENT_ID", "\"\"")
        buildConfigField("String", "GOOGLE_TV_CLIENT_SECRET", "\"\"")
    }
    if (project.hasProperty("fdroid")) sourceSets["release"].manifest.srcFile("src/fdroid/AndroidManifest.xml")
    if (play) {
        sourceSets["release"].manifest.srcFile("src/play/AndroidManifest.xml")
        // Build types' resources win over main's: TVphile's icon and banner replace Tiviate's.
        listOf("debug", "release").forEach { sourceSets[it].res.srcDir("src/play/res") }
    }

    // No Google-encrypted dependency list in the APK: F-Droid and IzzyOnDroid reject it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Sedate TV (-Psedate). Everything for it is here, so upstream merges stay easy:
    // - application ID us.sedation.tv (permanent) and the name "Sedate TV"; the Kotlin package stays app.tiviate;
    // - versions are upstream's x.y.z plus a fourth number, Sedate's own release (-PsedateRelease=N, 0 for test
    //   builds), and the version code is upstream's times 100 plus N, so every Sedate release updates the last;
    // - icon, banner and launcher colours from src/sedate/res (build types' resources win over main's), and its own
    //   texts in every language from src/sedate/assets (see SedateText.kt);
    // - debug and release both signed with the Sedate release key, so a box moves from a test build to a release
    //   without reinstalling. The key's properties file lives outside the repository (default
    //   ~/Developer/sedate-tv-keys/sedate.properties, or -PsedateKeystore=path), with keystore.properties' keys.
    if (sedate) {
        val sedateRelease = (findProperty("sedateRelease") as String?)?.toInt() ?: 0
        require(sedateRelease in 0..99) { "-PsedateRelease must be 0 to 99" }
        defaultConfig {
            applicationId = "us.sedation.tv"
            resValue("string", "app_name", "Sedate TV")
            versionCode = versionCode!! * 100 + sedateRelease
            versionName = "$versionName.$sedateRelease"
        }
        listOf("debug", "release").forEach { sourceSets[it].res.srcDir("src/sedate/res"); sourceSets[it].assets.srcDir("src/sedate/assets") }
        val sedateProps = Properties().apply {
            val path = findProperty("sedateKeystore") as String? ?: "${System.getProperty("user.home")}/Developer/sedate-tv-keys/sedate.properties"
            val f = file(path)
            if (f.exists()) f.inputStream().use { load(it) }
        }
        // Google Drive recordings: Robert's own Google client, from -PsedateGoogleClientId / -PsedateGoogleClientSecret
        // or googleClientId / googleClientSecret in the same properties file as the key. Never in the repository.
        val googleId = findProperty("sedateGoogleClientId") as String? ?: sedateProps.getProperty("googleClientId").orEmpty()
        val googleSecret = findProperty("sedateGoogleClientSecret") as String? ?: sedateProps.getProperty("googleClientSecret").orEmpty()
        require(googleId.all { it.isLetterOrDigit() || it in "-._" } && googleSecret.all { it.isLetterOrDigit() || it in "-_" }) { "The Google client ID or secret has unexpected characters" }
        defaultConfig {
            buildConfigField("String", "GOOGLE_TV_CLIENT_ID", "\"$googleId\"")
            buildConfigField("String", "GOOGLE_TV_CLIENT_SECRET", "\"$googleSecret\"")
        }
        if (sedateProps.getProperty("storeFile") != null) {
            val key = signingConfigs.create("sedate") {
                storeFile = file(sedateProps.getProperty("storeFile"))
                storePassword = sedateProps.getProperty("storePassword")
                keyAlias = sedateProps.getProperty("keyAlias")
                keyPassword = sedateProps.getProperty("keyPassword")
            }
            buildTypes.getByName("debug").signingConfig = key
            buildTypes.getByName("release").signingConfig = key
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin { jvmToolchain(17) }

ksp {
    arg("room.generateKotlin", "true")
    // Exported schemas let migrations be checked, so an update never wipes the viewer's data.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    // Menu and option icons (Apache-2.0); R8 keeps only the ones used.
    implementation(libs.compose.icons)
    // Android TV home screen rows (Favorites, Recent).
    implementation(libs.tvprovider)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.tv.material)
    implementation(libs.coroutines.android)
    implementation(libs.profileinstaller)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.room.paging)
    // AC3/E-AC3/DTS/MP2 audio the TV chip cannot decode (GPL-3.0; see NOTICE).
    implementation(libs.media3.ffmpeg.decoder)
    ksp(libs.room.compiler)
    androidTestImplementation(libs.room.testing)
    // room-testing reads schemas with kotlinx-serialization-json 1.8.1; tests resolve against the app's
    // classpath, so the app carries the matching core (Room pulls in 1.7.3 otherwise).
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.paging.runtime)
    implementation(libs.paging.compose)
    implementation(libs.okhttp)
    implementation(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    // rtsp:// channels (IP cameras, some providers): report #132 crashed on one.
    implementation(libs.media3.exoplayer.rtsp)
    // DASH (.mpd): most DRM-protected channels (Widevine, ClearKey, PlayReady) come this way.
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // Compose's test library brings Espresso 3.5, which fails on Android 16 phones; 3.7 works on both.
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.coroutines.test)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}
