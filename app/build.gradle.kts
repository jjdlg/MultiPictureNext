import java.util.Properties

// AGP 9 内置 Kotlin 支持，无需再单独应用 org.jetbrains.kotlin.android 插件。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---------------------------------------------------------------------------
// 可选正式签名（release）
//
// 只有「项目根目录存在 keystore.properties」且「它指定的密钥库文件真实存在」时才启用；
// 任一条件不满足就静默跳过 —— 从 GitHub 克隆源码的人无需任何密钥也能正常构建（release 产物
// 是未签名 APK，debug 完全不受影响），不会因为缺文件而构建失败。
//
// 安全约定：keystore.properties 与 *.jks 均已在 .gitignore 中，绝不入库。
// storeFile 是相对 app 模块目录的路径（keystore.properties 里写 release.jks 即 app/release.jks）。
// ---------------------------------------------------------------------------
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val keystoreStoreFile = keystoreProps.getProperty("storeFile")?.let { file(it) }
val hasReleaseKeystore = keystoreStoreFile?.exists() == true &&
    !keystoreProps.getProperty("storePassword").isNullOrBlank() &&
    !keystoreProps.getProperty("keyAlias").isNullOrBlank() &&
    !keystoreProps.getProperty("keyPassword").isNullOrBlank()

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
        minSdk = 33
        targetSdk = 35
        versionCode = 22
        versionName = "0.1.21"
    }

    androidResources {
        // 仅保留简体中文资源（含依赖库），默认 values/ 本身即为中文文案
        localeFilters += listOf("zh-rCN")
    }

    signingConfigs {
        // 只有本地具备密钥时才创建 release 签名配置；否则这个配置根本不存在，
        // 下面的 buildTypes.release 也不会引用它。
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = keystoreStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // 有本地密钥则使用正式签名；没有则产出未签名 APK（可直接分享源码，不影响构建）
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            // 发布包先关闭 R8：Compose / Miuix / WallpaperService 都依赖运行时与清单反射实例化，
            // 未经真机验证就开启混淆风险高。需要更小体积时把下面两个开关改为 true，
            // 并在 proguard-rules.pro 中补齐 keep 规则。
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
    implementation(libs.miuix.blur)
    implementation(libs.miuix.icons.symbol)
    implementation(libs.miuix.glass)
    implementation(libs.miuix.material)
}
