import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.lark.keyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "tel.halcyon.larkboard"
        minSdk = 26
        targetSdk = 36
        versionCode = 42
        versionName = "0.23.1"
    }

    // Play upload key: kept outside the repo (default ~/.android-keys/larkboard/keystore.properties,
    // or the file named by LARK_KEYSTORE_PROPERTIES). Without it, release builds are unsigned.
    val keystoreProps = file(
        System.getenv("LARK_KEYSTORE_PROPERTIES")
            ?: "${System.getProperty("user.home")}/.android-keys/larkboard/keystore.properties",
    )
    val uploadKey = if (keystoreProps.isFile) {
        val props = Properties().apply { keystoreProps.inputStream().use { load(it) } }
        signingConfigs.create("upload") {
            storeFile = file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    } else null

    buildTypes {
        // `./gradlew assembleDebug -PdevCopy`: a copy that installs next to the Play version
        // (tel.halcyon.larkboard.dev, "LarkBoard Dev"), for testing on a phone that has LarkBoard from Play.
        if (project.hasProperty("devCopy")) {
            debug {
                applicationIdSuffix = ".dev"
                versionNameSuffix = "-dev"
            }
        }
        release {
            signingConfig = uploadKey
            if (project.hasProperty("devCopy")) {
                applicationIdSuffix = ".dev"
                versionNameSuffix = "-dev-release"
                signingConfig = signingConfigs["debug"]
            }
            // Shrunk and renamed by R8 (settings.gradle.kts), which Google Play asks for. What must keep its name is in
            // proguard-rules.pro; the libraries bring rules of their own. Test the shrunk code itself, not only debug
            // builds: `./gradlew assembleRelease -PdevCopy` is LarkBoard Dev made this way, with the debug receiver.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    if (project.hasProperty("devCopy")) {
        sourceSets["debug"].res.srcDir("src/devCopy/res")
        sourceSets["release"].apply {
            res.srcDir("src/devCopy/res")
            java.srcDir("src/debug/java")
            kotlin.srcDir("src/debug/java")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.anthropic:anthropic-java:3.22.0")
    // On-device engines: Gemini Nano through Android AICore, and Gemma through LiteRT-LM.
    implementation("com.google.mlkit:genai-prompt:1.0.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.security:security-crypto:1.0.0")
    implementation("androidx.core:core-ktx:1.13.1")

    // Settings screen: Jetpack Compose + Material 3.
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")

    testImplementation("junit:junit:4.13.2")
}
