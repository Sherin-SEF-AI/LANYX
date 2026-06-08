plugins {
    alias(libs.plugins.android.application)
    // Kotlin support is built into AGP 9+ (android.builtInKotlin); applying the
    // org.jetbrains.kotlin.android plugin is now an error.
}

android {
    namespace = "com.lanyx.mapper"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lanyx.mapper"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // R8-shrunk build that installs without a release keystore, for verifying minification on-device.
        create("releaseTest") {
            initWith(getByName("release"))
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // .tflite must not be compressed in the APK or the memory-mapped load fails.
    // AGP 9 already adds this by default; kept explicit for safety / non-.tflite extensions.
    androidResources {
        noCompress += "tflite"
    }

    packaging {
        jniLibs {
            // 16 KB page alignment is enforced for Play submissions (targetSdk 36 / AGP 9).
            useLegacyPackaging = false
            // litert-gpu and litert-gpu-api can both carry the GPU JNI .so.
            pickFirsts += listOf(
                "**/libtensorflowlite_gpu_jni.so",
                "**/libtensorflowlite_jni.so"
            )
        }
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/{AL2.0,LGPL2.1}"
            )
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

// Kotlin bytecode target. No toolchain dependency — compiles with whatever JDK runs Gradle
// (AGP 9 requires JDK 17+), targeting JVM 17 to match compileOptions.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Guard: never let a stale org.tensorflow:tensorflow-lite artifact sneak in transitively.
// LiteRT V1 already ships the org.tensorflow.lite.* classes; a second copy would duplicate
// the Interpreter class and break the build.
configurations.all {
    exclude(group = "org.tensorflow", module = "tensorflow-lite")
    exclude(group = "org.tensorflow", module = "tensorflow-lite-gpu")
    exclude(group = "org.tensorflow", module = "tensorflow-lite-support")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    // ARCore (pose + camera frames)
    implementation(libs.arcore)

    // LiteRT V1 (Interpreter + GPU delegate, classes in org.tensorflow.lite.*)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.litert.gpu.api)

    // GPS
    implementation(libs.play.services.location)

    // Logging
    implementation(libs.timber)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.espresso.core)
}
