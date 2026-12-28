plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bdsu.app"
    compileSdk = 34
    signingConfigs {
        create("release") {
            // The signing key is never copied into the source tree. Point the build
            // at it with BDSY_KEYSTORE_FILE (or place bdsu-release.keystore in app/).
            // Signing is conditional: if the keystore file and passwords are provided
            // via environment variables (BDSY_KEYSTORE_FILE, KEYSTORE_PASSWORD, KEY_PASSWORD),
            // the release config will be populated; otherwise the release build will use
            // no signing (unsigned release) and must be signed manually after the build.
            val storeFile = file(System.getenv("BDSY_KEYSTORE_FILE") ?: "bdsu-release.keystore")
            val storePassword = System.getenv("KEYSTORE_PASSWORD") ?: System.getProperty("keystore.password") ?: ""
            val keyAlias = "bdsu"
            val keyPassword = System.getenv("KEY_PASSWORD") ?: System.getProperty("key.password") ?: ""
            // Conditionally populate signing properties only when all required values are present.
            if (storeFile.exists() && storePassword.isNotBlank() && keyPassword.isNotBlank()) {
                this.storeFile = storeFile
                this.storePassword = storePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }
    defaultConfig {
        applicationId = "com.ayzlol.bdsu"
        minSdk = 29
        targetSdk = 34
        versionCode = 127
        versionName = "1.7.2"
        // The UI is English-only; drop translations bundled by AndroidX libraries.
        resourceConfigurations += "en"
    }
    buildTypes {
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The signingConfigs entry above is only populated when the keystore
            // file and passwords are present. Wiring it here fixes the release bug
            // where the config was created but never used (every release APK was
            // unsigned). Without a keystore we leave it unset so assembleRelease
            // still produces an unsigned APK instead of failing on storeFile.
            val configured = signingConfigs.getByName("release")
            if (configured.storeFile != null) signingConfig = configured
        }
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "DebugProbesKt.bin",
                "kotlin/**",
                "kotlin-tooling-metadata.json",
                "META-INF/com/**"
            )
        }
    }
    dependenciesInfo {
        includeInApk = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Compose and activity-compose already pull coroutines transitively; declare
    // it explicitly so the Dispatchers.IO / StateFlow use in MainActivity cannot
    // silently depend on a transitive version.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("org.tukaani:xz:1.9")
    testImplementation("junit:junit:4.13.2")
}