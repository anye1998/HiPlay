plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.shilapi.xcertplay"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.anye1998.hiplay"
        minSdk = 24
        targetSdk = 37
        versionCode = 78
        versionName = "1.1.3"

    }

    // Release signing is optional. CI without the four secrets produces an unsigned release APK
    // instead of failing the whole build, which keeps tag and pull-request builds useful.
    val releaseKeystore = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull?.let { file(it) }
    val releaseSigning = releaseKeystore?.takeIf { it.isFile }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = releaseSigning
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").getOrElse("")
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").getOrElse("")
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").getOrElse("")
            }
        }
    }

    buildTypes {
        debug {
            // No applicationId suffix: the receiver is installed under its real name
            // (com.anye1998.hiplay) so `adb shell am start -n com.anye1998.hiplay/...` and the two
            // launcher aliases are the same in a test build and a release build. A debug build and a
            // release build therefore cannot sit side by side.
            versionNameSuffix = "-debug"
            // A car-side build must keep one signing identity across rebuilds. Android derives the
            // app UID from the signature, and the HiChain keystore (app_hicar-huks) is encrypted
            // against that UID: re-signing with a fresh debug key makes the stored pairing keys
            // unreadable (`ksf file flag is invalid`, rc=-1015), so the phone's next AUTHENTICATE
            // fails with HC_VERIFY_PROOF_FAILED and the car looks like a device it cannot prove
            // itself to be.
            //
            // A supplied car keystore wins; without one the build keeps AGP's own debug key. It must
            // NOT be assigned `null` here: that removes the signing config rather than falling back,
            // and `assembleDebug` then emits `mobile-debug-unsigned.apk`, which a car refuses to
            // install ("no certificate").
            releaseSigning?.let { signingConfig = signingConfigs.getByName("release") }
        }
        release {
            // Not shrunk, on purpose, and the old `optimization { enable = false }` line said the same
            // thing: this build type is off by default, and turning it on needs proof that nothing
            // reachable only by name survives. There is name-based code (the `app_process` entry
            // points, the HiChain JNI, `SystemProperties`), keep rules exist for the first two, and
            // the log text is built from enum `name` values, but no instrumentation test covers an
            // obfuscated build on a car. Enabling R8 is a task with its own verification, not a
            // comment change; the unbundling that mattered (media3, WorkManager, jmdns, BouncyCastle)
            // is already done.
            // Release stays deliberately unsigned without the four CI secrets: an APK signed with a
            // throwaway key would look installable and then break the pairing keystore above.
            releaseSigning?.let { signingConfig = signingConfigs.getByName("release") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(project(":common"))
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// No implicit import: a credential file that reaches `assets/` is a build error. This is the only
// enforcement left from the CarPlay era's authentication material; the HiCar path has no such files,
// so every match here is a mistake (a keystore copied next to the sources, a `.p12` left by a tool).
val credentialAssets = files(android.sourceSets.flatMap { source ->
    source.assets.directories.map { directory ->
        fileTree(directory) {
            include("**/*.pk8", "**/*.p7b", "**/*.key", "**/*.pem", "**/*.p12",
                "**/*.pfx", "**/*.jks", "**/*.keystore")
        }
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject credential files in APK assets."
    val filesToCheck = credentialAssets
    inputs.files(filesToCheck)
    doLast {
        val unexpected = filesToCheck.files
        check(unexpected.isEmpty()) { "Unexpected credential files in APK assets: ${unexpected.joinToString()}" }
    }
}
tasks.named("preBuild") { dependsOn(rejectBundledCredentials) }
