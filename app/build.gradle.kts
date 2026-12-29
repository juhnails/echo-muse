import java.net.URL
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

val museGadgetSdkVersion = "v0.4.0"

// openWakeWord v0.5.1 official TFLite models, downloaded at build time and
// verified against pinned SHA-256 hashes (the alexa classifier is
// CC BY-NC-SA: personal use on Germano's Echo, not for redistribution).
// asset name -> (release file, sha256)
val owwModels = mapOf(
    "melspectrogram.tflite" to ("melspectrogram.tflite" to
        "96fa0adccb6e8cf95cb14465409a1a2898ee4a96a85bb9ed3c7eb0e68bf163e8"),
    "embedding_model.tflite" to ("embedding_model.tflite" to
        "c0aea21eb84a4ce90a08c870da41b7a7173b45269e6a3207c71d67c40f3a59d8"),
    "alexa.tflite" to ("alexa_v0.1.tflite" to
        "7333a317a790070a7f3432b81d9439c779481cc4ebd67c73da7174ea3cf48397"),
)
val owwAssetsDir = layout.buildDirectory.dir("generated/owwAssets")

fun sha256Hex(file: java.io.File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val downloadOpenWakeWordModels by tasks.registering {
    description = "Download pinned openWakeWord alexa TFLite models into generated assets"
    outputs.dir(owwAssetsDir)
    doLast {
        val dir = owwAssetsDir.get().asFile.resolve("oww")
        dir.mkdirs()
        for ((assetName, spec) in owwModels) {
            val (releaseFile, expectedSha) = spec
            val target = dir.resolve(assetName)
            if (target.isFile && sha256Hex(target) == expectedSha) continue
            val url = URL(
                "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/$releaseFile"
            )
            val tmp = dir.resolve("$assetName.tmp")
            url.openStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            val actualSha = sha256Hex(tmp)
            check(actualSha == expectedSha) {
                "SHA-256 mismatch for $releaseFile: $actualSha != $expectedSha"
            }
            tmp.renameTo(target)
        }
    }
}

android {
    namespace = "jp.nuits.echomuse"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse"
        minSdk = 30
        targetSdk = 34
        versionCode = 21
        versionName = "1.0.1"
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDirs("src/main/assets", owwAssetsDir.get().asFile)
        }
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

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") {
    dependsOn(downloadOpenWakeWordModels)
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    // openWakeWord runtime; 2.14.0 still ships armeabi-v7a (cronos is ARM32).
    implementation("org.tensorflow:tensorflow-lite:2.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.nuitsjp.muse-gadget-android:media-rtc:$museGadgetSdkVersion")
    implementation("com.github.nuitsjp.muse-gadget-android:wakeword:$museGadgetSdkVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
