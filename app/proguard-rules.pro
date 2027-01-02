-dontwarn javax.annotation.**
-keep class com.rwmodstudio.core.** { *; }
# 原生崩溃捕获 JNI 入口：方法名与 C 层符号一一对应，不能被混淆/删除
-keep class com.rwmodstudio.NativeCrashCapture { *; }
-keep class kotlinx.serialization.** { *; }

# Core library desugaring
-keep class java.util.** { *; }
-keep class java.time.** { *; }

# sora-editor
-keep class io.github.rosemoe.sora.** { *; }
-keep class io.github.rosemoe.sora.langs.textmate.** { *; }
-keep class org.eclipse.tm4e.** { *; }
-dontwarn org.eclipse.tm4e.**

# jcodings（sora-editor language-textmate 内部使用，避免 R8 删除编码实现类）
-keep class org.jcodings.** { *; }
-dontwarn org.jcodings.**

# Kotlin stdlib 内部实现被 sora-editor 反射引用
-dontwarn kotlin.Cloneable$DefaultImpls

# 原版 RWX 游戏引擎（原样搬运的 rwx-engine / rwx-android，供反射与 Koin 注入使用）
-keep class com.corrodinggames.** { *; }
-keep class io.github.rwx.** { *; }
-dontwarn com.corrodinggames.**
-dontwarn io.github.rwx.**

# Apache HttpComponents 在 Android 缺失的 GSS/Kerberos 类（单模组离线演示不触发）
-dontwarn org.ietf.jgss.**
-dontwarn org.apache.http.**
-dontwarn javax.security.auth.kerberos.**
