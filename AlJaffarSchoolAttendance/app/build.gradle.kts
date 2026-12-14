import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}
android {
    namespace = "com.aljaffar.attendance"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.aljaffar.attendance"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        versionName = "0.1.0"
    }
  buildFeatures { compose = true }

compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlinOptions {
    jvmTarget = "17"
}

    // Stable CI debug signing is configured only when a private keystore is supplied.
    val ciKeystorePath = System.getenv("ANDROID_DEBUG_KEYSTORE_PATH")
    if (!ciKeystorePath.isNullOrBlank()) {
        signingConfigs.create("ciDebug") {
            storeFile = file(ciKeystorePath)
            storePassword = System.getenv("ANDROID_DEBUG_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_DEBUG_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_DEBUG_KEY_PASSWORD")
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("ciDebug")
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation(platform("com.google.firebase:firebase-bom:34.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-storage")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // OpenCV DNN runtime: YuNet detection + SFace identity embeddings, fully on-device.
    implementation("org.opencv:opencv:4.10.0")
    implementation("androidx.media3:media3-common:1.5.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
}


// Download the exact upstream OpenCV Zoo ONNX weights at build time and package
// them as APK assets. Runtime inference is offline; checksums prevent model substitution.
val faceModelAssetsDir = layout.buildDirectory.dir("generated/faceModels/assets")
val prepareFaceModelAssets by tasks.registering {
    outputs.dir(faceModelAssetsDir)
    doLast {
        val modelDir = faceModelAssetsDir.get().asFile.resolve("face_models")
        modelDir.mkdirs()

        fun fetchVerified(fileName: String, expectedSha256: String, upstreamPath: String) {
            val destination = modelDir.resolve(fileName)
            fun sha256(file: java.io.File): String {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            }
            if (destination.isFile && sha256(destination) == expectedSha256) return
            destination.delete()
            val pinnedCommit = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
            val url = URL(
                "https://media.githubusercontent.com/media/opencv/opencv_zoo/$pinnedCommit/$upstreamPath"
            )
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 180_000
                setRequestProperty("User-Agent", "AlJaffarSchoolAttendance-ModelSetup")
            }
            connection.getInputStream().use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
            val actual = sha256(destination)
            if (actual != expectedSha256) {
                destination.delete()
                throw GradleException(
                    "Face model checksum mismatch for $fileName. Expected $expectedSha256 but received $actual."
                )
            }
        }

        fetchVerified(
            "face_detection_yunet_2023mar.onnx",
            "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
            "models/face_detection_yunet/face_detection_yunet_2023mar.onnx"
        )
        fetchVerified(
            "face_recognition_sface_2021dec.onnx",
            "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79",
            "models/face_recognition_sface/face_recognition_sface_2021dec.onnx"
        )
    }
}

android.sourceSets.getByName("main").assets.srcDir(faceModelAssetsDir)
tasks.named("preBuild").configure { dependsOn(prepareFaceModelAssets) }
