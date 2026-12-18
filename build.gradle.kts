// 根工程构建脚本：只声明插件版本，不做其它配置。
// AGP 8.6.1 要求 Gradle >= 8.7，compileSdk 35 需要 AGP >= 8.6.0，因此这里锁定 8.6.1。
plugins {
    id("com.android.application") version "8.6.1" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}

tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}