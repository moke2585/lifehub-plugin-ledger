import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// 与宿主共用同一套本地签名属性或环境变量，不提交私钥与口令。
val releaseStoreFile = providers.gradleProperty("lifehub.release.storeFile").orNull
    ?: System.getenv("LIFEHUB_RELEASE_STORE_FILE")
val releaseStorePassword = providers.gradleProperty("lifehub.release.storePassword").orNull
    ?: System.getenv("LIFEHUB_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = providers.gradleProperty("lifehub.release.keyAlias").orNull
    ?: System.getenv("LIFEHUB_RELEASE_KEY_ALIAS")
val releaseKeyPassword = providers.gradleProperty("lifehub.release.keyPassword").orNull
    ?: System.getenv("LIFEHUB_RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { !it.isNullOrBlank() }

// 独立构建（ADR-0016）：共享库即根项目（":"），SDK 走 Maven 构件，版本见 gradle.properties。
val lifehubSdkVersion = providers.gradleProperty("lifehubSdkVersion").get()

android {
    namespace = "com.lifehub.plugin.ledger.apk"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lifehub.plugin.ledger"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "1.12.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        // provider 用 BuildConfig.DEBUG 区分是否放行 debug 宿主包。
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":"))
    implementation(libs.androidx.core.ktx)
    implementation("com.lifehub:plugin-api:$lifehubSdkVersion")
    implementation("com.lifehub:plugin-runtime:$lifehubSdkVersion")
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// Robolectric 的 android-all jar 交给 Gradle 解析并离线使用：测试运行期不再从 Maven Central 下载，
// runner 网络抖动不会再让单测与发布偶发失败，依赖统一走 Gradle 缓存（setup-gradle 可缓存）。
// 坐标必须与 Robolectric 4.14.1 DefaultSdkProvider 中对应 SDK 的 instrumented 版本一致：
// 14 是测试声明的 @Config(sdk = [34])，15 是加载 app package 时按 targetSdk 钳到的最高受支持 SDK。
// 新增 @Config(sdk = [...]) 时同步补充；升级 Robolectric 后按其 DefaultSdkProvider 校正。
// 两个版本属于同一模块，必须各用一个 configuration：同一 configuration 内 Gradle 冲突解析只保留最高版本。
val robolectricAndroidAll34: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val robolectricAndroidAll35: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    robolectricAndroidAll34("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    robolectricAndroidAll35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}

val robolectricJarDir = layout.buildDirectory.dir("robolectric-jars")

val prepareRobolectricJars by tasks.registering(Sync::class) {
    from(robolectricAndroidAll34, robolectricAndroidAll35)
    into(robolectricJarDir)
}

tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricJarDir.get().asFile.absolutePath)
}
