plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "dev.kalle.aichat"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "dev.kalle.aichat"
        minSdk = 28
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.1"
        testInstrumentationRunner = "dev.kalle.aichat.NotesChecks"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                targets += listOf("aichat", "aichat_model_files", "aichat_litert")
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
    signingConfigs.getByName("debug") { storeFile = rootProject.file(".signing/aichat.keystore") }
    // A normal checkout uses Android's local debug key. Release keys stay outside Git.
    val releaseStore = providers.environmentVariable("SIRKNOTE_KEYSTORE").orNull
    if (releaseStore != null) {
        signingConfigs.create("release") {
            storeFile = file(releaseStore)
            storePassword = providers.environmentVariable("SIRKNOTE_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("SIRKNOTE_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("SIRKNOTE_KEY_PASSWORD").get()
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("release") }
    }
    buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("debug"); isDebuggable = false }
    buildFeatures { compose = true }
    sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("gemma4-audit"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            install("gkeepapi==0.17.1")
            install("gpsoauth==3.0.1")
        }
    }
}
dependencies {
    implementation(files(
        "../third_party/commonmark-0.28.0.jar",
        "../third_party/commonmark-ext-gfm-strikethrough-0.28.0.jar",
    ))
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
    implementation("com.bytedance:bytehook:1.1.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    outputs.file(layout.buildDirectory.file("gemma4-audit/cases.json"))
}
tasks.matching { it.name in setOf("mergeDebugAndroidTestAssets", "generateDebugAndroidTestLintModel", "lintAnalyzeDebugAndroidTest") }.configureEach {
    dependsOn("testDebugUnitTest")
}
