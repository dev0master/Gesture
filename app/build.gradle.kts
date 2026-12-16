import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Release signing: read from keystore.properties (git-ignored) when present.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.imaa.gestures"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.imaa.gestures"
        minSdk = 26
        targetSdk = 35
        // CI passes -PversionName=1.2.3 -PversionCode=10203 from the release tag.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "0.1.0"

        resourceConfigurations += listOf("en", "ar")
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    // One APK per CPU architecture instead of a fat APK carrying MediaPipe's
    // native libraries for every ABI. MediaPipe 0.10.21 ships arm64-v8a,
    // armeabi-v7a and x86 only (no x86_64).
    splits {
        abi {
            isEnable = true
            reset()
            // Override with -Pabis=... . Recent x86_64 emulator images run the
            // arm64-v8a APK through ARM translation; an x86_64 split would
            // crash for lack of MediaPipe's native library.
            val abis = providers.gradleProperty("abis").orNull
                ?.split(',')?.map { it.trim() }
                ?: listOf("arm64-v8a", "armeabi-v7a")
            include(*abis.toTypedArray())
            isUniversalApk = false
        }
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
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        named("main") {
            java.srcDirs("src/main/kotlin")
        }
        named("test") {
            java.srcDirs("src/test/kotlin")
        }
    }

    androidResources {
        // MediaPipe model files must remain uncompressed for mmap loading.
        noCompress += "task"
    }

    packaging {
        jniLibs {
            // Store native libs compressed: much smaller APK file to download/share.
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/META-INF/*.kotlin_module",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
            )
        }
    }

    // Dependency metadata blob is only useful for Play Store; drop it from the APK.
    testOptions {
        // android.jar stubs (e.g. Log) return defaults instead of throwing.
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.testLogging { showStandardStreams = true } }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.preference.ktx)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)

    implementation(libs.mediapipe.tasks.vision) {
        // MediaPipe leaks the AutoValue annotation *processor* onto the runtime
        // classpath. It is compile-time only; keep just auto-value-annotations.
        exclude(group = "com.google.auto.value", module = "auto-value")
    }

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
