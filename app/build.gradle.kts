import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 从 local.properties 读取签名信息，避免把密码提交到仓库
val localProperties = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        localFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.rwmodstudio"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        // 包名：应用的唯一标识，修改后相当于变成一个新应用，已安装用户会丢失数据
        applicationId = "com.rwmodstudio"
        minSdk = 21
        targetSdk = 34
        // 版本号：每次发布新版本必须 +1，且只能增加不能减少
        versionCode = 139
        // 版本名称：对外展示给用户看的版本号
        versionName = "1.16.2.64"

        // 默认 AI API Key：从 local.properties 注入（不提交源码，防公开仓库泄露密钥）
        // 未配置时为空串，用户需在开发者模式自行填写
        val defaultAiApiKey = localProperties.getProperty("DEFAULT_AI_API_KEY") ?: ""
        buildConfigField("String", "DEFAULT_AI_API_KEY", "\"$defaultAiApiKey\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 原生崩溃捕获库只保留真机与模拟器常用 ABI
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file(localProperties.getProperty("RELEASE_STORE_FILE") ?: "")
            storePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD") ?: ""
            keyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS") ?: ""
            keyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD") ?: ""
        }
    }

    buildTypes {
        debug {
            // 测试版使用独立包名后缀，可和正式版共存安装（互不影响数据、不覆盖）
            // 注意：正式版 applicationId 不受影响，仍是 com.rwmodstudio
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    testOptions {
        unitTests {
            // JVM 单测允许 android.util.Log 等返回默认值，避免未 mock 抛异常
            isReturnDefaultValues = true
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // httpclient/httpcore 同时带 META-INF/DEPENDENCIES，打包去重
            excludes += "/META-INF/DEPENDENCIES"
            // 注意：assets/tables/ 是 Android assets，不是 Java resources，
            // 这里写 "tables/**" 不会生效；如需裁剪请在 assets 目录直接删除。
        }
    }
}

dependencies {
    // 原版 RWX 游戏内核（core 全量源码 + 宿主边界桩），单模组验证经 RwxEngineHost 接入
    implementation(project(":rwx-engine"))
    // 原版 RWX Android 图形/渲染实现（原样搬运的 Android 图形栈）
    implementation(project(":rwx-android"))

    // Core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    // Core library desugaring (required by sora-editor)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")

    // Serialization
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // sora-editor
    implementation(platform("io.github.rosemoe:editor-bom:0.24.6"))
    implementation("io.github.rosemoe:editor")
    implementation("io.github.rosemoe:language-textmate") {
        exclude(group = "org.jruby.jcodings", module = "jcodings")
    }
    implementation(files("libs/jcodings-1.0.63-noreader.jar"))

    // Debug
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Unit tests
    testImplementation(kotlin("test"))
}




