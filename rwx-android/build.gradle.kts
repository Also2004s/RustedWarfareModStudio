plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.rwx.android"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        targetSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // 原版 JVM 游戏核心（解析/模拟/规则全部来自 :rwx-engine，本模块不自写规则）
    implementation(project(":rwx-engine"))

    // 与 app 模块复用同一版本，避免引入重复 androidx 工件
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Compose（仅用于承载原版 AndroidGameSession.attach 所需的 ComposeView 占位叠加层）
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")

    // 原版 AndroidPlatformBridge 构造 mod ClassLoader / 主服 HttpClient 用到的 Apache HttpClient
    implementation("org.apache.httpcomponents:httpclient:4.5.14")
}
