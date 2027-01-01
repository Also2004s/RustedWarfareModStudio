plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

sourceSets {
    main {
        java.srcDirs("src/main/java")
        kotlin.srcDirs("src/main/java")
    }
}

// 同一目录同时注册给 java / kotlin 源集，编译产物在两个 classes 目录各有一份相同 .class；
// 打 jar 时去重，避免重复条目报错。（仅打包策略，不改游戏源码）
tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // 原版源码树附带的 JetBrains 注解与 Android 依赖中的 annotations 工件重复，打包时排除，避免 R8 报重复类。
    exclude("org/jetbrains/annotations/**")
    // 真实 Compose 依赖由 Android 模块提供，宿主占位注解不打入 jar，避免 R8 重复类。
    exclude("androidx/compose/**")
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")
    implementation("org.apache.httpcomponents:httpclient:4.5.14")
    implementation(kotlin("reflect"))
    testImplementation(kotlin("test"))
}