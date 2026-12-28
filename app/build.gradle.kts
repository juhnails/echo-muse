import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// Local "eco"/"muse" wake word: Vosk PT small model, embedded as an asset
// exactly like the 0.3.2 build. Downloaded at build time (32 MB) instead of
// committed, pinned by SHA-256.
val voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip"
val voskModelSha256 = "6e1ce909032e1afa7a88e68a3d628ecafff302bdf195befab308826c395e93b7"
val voskAssetsDir = layout.buildDirectory.dir("generated/voskAssets")

val downloadVoskModel by tasks.registering {
    inputs.property("url", voskModelUrl)
    inputs.property("sha256", voskModelSha256)
    val outFile = voskAssetsDir.map { it.file("vosk-pt-0.3.zip") }
    outputs.file(outFile)
    doLast {
        val out = outFile.get().asFile
        out.parentFile.mkdirs()
        val tmp = File(out.parentFile, out.name + ".part")
        URI(voskModelUrl).toURL().openStream().use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(digest == voskModelSha256) { "Vosk model SHA-256 mismatch: $digest" }
        Files.move(
            tmp.toPath(), out.toPath(),
            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
        )
    }
}

tasks.matching { it.name.matches(Regex("merge.*Assets")) }
    .configureEach { dependsOn(downloadVoskModel) }

val museGadgetSdkVersion = "v0.4.0"

android {
    namespace = "jp.nuits.echomuse"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse"
        minSdk = 30
        targetSdk = 34
        versionCode = 6
        versionName = "0.3.3"
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    sourceSets {
        getByName("main") { assets.srcDir(voskAssetsDir) }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.nuitsjp.muse-gadget-android:media-rtc:$museGadgetSdkVersion")
    implementation("com.github.nuitsjp.muse-gadget-android:wakeword:$museGadgetSdkVersion")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
