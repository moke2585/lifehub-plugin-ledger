import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 根项目同时是共享库模块；为让子模块（apk）带版本请求 android-application 时能匹配到
    // 根构建记录的插件请求，这里显式 apply false 声明（与宿主根构建同款写法）。
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// 独立构建（ADR-0016）：SDK 通过 Maven 构件解析，版本见 gradle.properties 的 lifehubSdkVersion。
val lifehubSdkVersion = providers.gradleProperty("lifehubSdkVersion").get()

android {
    namespace = "com.lifehub.plugins.ledger"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api("com.lifehub:plugin-api:$lifehubSdkVersion")
    implementation("com.lifehub:plugin-runtime:$lifehubSdkVersion")
    implementation(libs.kotlinx.serialization.json)
    testImplementation("com.lifehub:plugin-testing:$lifehubSdkVersion")
    testImplementation("com.lifehub:dev-harness:$lifehubSdkVersion")
    testImplementation(libs.junit)
}
