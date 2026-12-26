import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("com.google.gms.google-services")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.nlp.digitox"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = "28.2.13676358"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = JavaVersion.VERSION_17.toString()
    }

    defaultConfig {
        applicationId = "com.nlp.digitox"
        minSdk = 26  // Required by tflite_flutter (Android 8.0+)
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    // Read ONLY client-safe keys from the gitignored root `.env` at build time
    // so plain `flutter run` / Android Studio works without needing
    // `--dart-define-from-file=.env`, while keeping server-only credentials
    // (CLOUDINARY_API_SECRET, CLOUDINARY_ROOT_API_SECRET, etc.) out of the APK.
    val envMap = mutableMapOf<String, String>()
    val rootEnvFile = rootProject.file("../.env")
    if (rootEnvFile.exists()) {
        rootEnvFile.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (line.isNotEmpty() && !line.startsWith("#") && line.contains("=")) {
                val idx = line.indexOf('=')
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim().trim('"', '\'')
                envMap[key] = value
            }
        }
    }
    fun envField(key: String): String {
        val escaped = (envMap[key] ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }
    defaultConfig {
        buildConfigField("String", "GROQ_API_KEY", envField("GROQ_API_KEY"))
        buildConfigField("String", "GEMINI_API_KEY", envField("GEMINI_API_KEY"))
        buildConfigField("String", "CLOUDINARY_CLOUD_NAME", envField("CLOUDINARY_CLOUD_NAME"))
        buildConfigField("String", "CLOUDINARY_UPLOAD_PRESET", envField("CLOUDINARY_UPLOAD_PRESET"))
        buildConfigField("String", "CLOUDINARY_CLEANUP_WEBHOOK_URL", envField("CLOUDINARY_CLEANUP_WEBHOOK_URL"))
        buildConfigField("String", "SESSION_COMPLETE_WEBHOOK_URL", envField("SESSION_COMPLETE_WEBHOOK_URL"))
    }

    // Release signing — credentials come from android/key.properties,
    // which is gitignored and must exist locally / in CI secrets.
    val keystorePropertiesFile = rootProject.file("key.properties")
    val keystoreProperties = Properties()
    val hasKeystoreProperties = keystorePropertiesFile.exists()
    if (hasKeystoreProperties) {
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    }

    signingConfigs {
        create("release") {
            if (hasKeystoreProperties) {
                val storeFilePath = keystoreProperties["storeFile"] as String
                val appRelativeFile = file(storeFilePath)
                storeFile = if (appRelativeFile.exists()) appRelativeFile else rootProject.file(storeFilePath)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            // `debugSymbolLevel = "full"` extracted and packaged the full
            // native debug symbols for every .so on every release build —
            // minutes of extra packaging work and a huge AAB, for symbols the
            // Play upload never receives (the `debugSymbols:` line in
            // .github/workflows/build_and_deploy.yml is commented out).
            // "none" keeps the release build lean and fast.
            ndk {
                debugSymbolLevel = "none"
            }
            resValue("string", "app_name", "NLP digitox")
            // Fail loudly and early instead of silently producing an
            // unsigned/misconfigured release build when key.properties is missing.
            signingConfig = if (hasKeystoreProperties) {
                signingConfigs.getByName("release")
            } else {
                throw GradleException(
                    "android/key.properties not found — required for a release build. " +
                    "See README for setup, or run a debug build instead."
                )
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        getByName("debug") {
            resValue("string", "app_name", "NLP digitox")
            signingConfig = signingConfigs.getByName("debug")
        }

        getByName("profile") {
            resValue("string", "app_name", "NLP digitox")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

flutter {
    source = "../.."
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation("androidx.work:work-runtime:2.9.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
