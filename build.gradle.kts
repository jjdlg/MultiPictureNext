// 顶层构建脚本：仅声明插件版本，具体配置在各模块中完成。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
