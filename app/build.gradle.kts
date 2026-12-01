// AGP 9 内置 Kotlin 支持，无需再单独应用 org.jetbrains.kotlin.android 插件。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.multipicture.next"
    // 说明：Miuix 0.9.4（最新稳定版）传递依赖 Compose 1.12 / material-color-utilities 5.0.1，
    // 其 AAR 元数据强制 minCompileSdk=37。compileSdk 只决定编译时可见的 API，
    // 不改变运行时行为；运行时行为仍由 targetSdk = 35 决定。
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.multipicture.next"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    androidResources {
        // 仅保留简体中文资源（含依赖库），默认 values/ 本身即为中文文案
        localeFilters += listOf("zh-rCN")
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
}
