import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

android {
    namespace = "com.diy.automations.ext.hilight"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.diy.automations.ext.hilight"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    signingConfigs {
        val envKs = System.getenv("SMART_KEYSTORE_PATH")
        val propsFile = file("${System.getProperty("user.home")}/keystores/smart-release.properties")
        when {
            !envKs.isNullOrBlank() && file(envKs).exists() -> {
                create("release") {
                    storeFile = file(envKs)
                    storePassword = System.getenv("SMART_KEYSTORE_PASSWORD") ?: ""
                    keyAlias = System.getenv("SMART_KEY_ALIAS") ?: "smart_release"
                    keyPassword = System.getenv("SMART_KEY_PASSWORD") ?: storePassword
                }
            }
            propsFile.exists() -> {
                val p = Properties().apply { propsFile.inputStream().use { load(it) } }
                val ksFile = file(p.getProperty("storeFile", ""))
                if (ksFile.exists()) {
                    create("release") {
                        storeFile = ksFile
                        storePassword = p.getProperty("storePassword", "")
                        keyAlias = p.getProperty("keyAlias", "smart_release")
                        keyPassword = p.getProperty("keyPassword", storePassword)
                    }
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
                ?: if (project.findProperty("allowDebugReleaseSigning")?.toString().equals("true", ignoreCase = true)) {
                    signingConfigs.getByName("debug")
                } else {
                    null
                }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
