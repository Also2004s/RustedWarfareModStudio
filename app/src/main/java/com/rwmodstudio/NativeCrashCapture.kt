package com.rwmodstudio

import android.content.Context
import android.util.Log
import java.io.File

/** 应用自带的原生层崩溃现场捕获：闪退前把信号、线程、调用地址与内存模块写入私有目录小报告。 */
object NativeCrashCapture {
    private const val TAG = "NativeCrashCapture"
    private const val LIB_NAME = "rwx_nativecrash"
    private const val CRASH_DIR = "crash"
    private const val NATIVE_DIR = "native"

    @Volatile
    private var installed: Boolean = false

    private external fun nativeInstall(dir: String)
    private external fun nativeTestCrash()

    @Synchronized
    fun install(context: Context) {
        if (installed) return
        val dir = dumpDirectory(context)
        runCatching { dir.mkdirs() }
        try {
            System.loadLibrary(LIB_NAME)
            nativeInstall(dir.absolutePath)
            installed = true
        } catch (t: Throwable) {
            Log.w(TAG, "native crash capture unavailable: ${t.javaClass.name}: ${t.message}")
        }
    }

    fun dumpDirectory(context: Context): File =
        File(File(context.applicationContext.filesDir, CRASH_DIR), NATIVE_DIR)

    fun listDumps(context: Context): List<File> {
        val dir = dumpDirectory(context)
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.name.endsWith(".dump") }
            .sortedByDescending { it.lastModified() }
    }

    fun clearDumps(context: Context) {
        val dir = dumpDirectory(context)
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.isFile) file.delete()
            }
        }
    }

    /** 仅测试用：立刻触发一次原生 SIGABRT，验证崩溃现场能否写盘并在下次启动弹出。 */
    fun triggerTestCrash() {
        if (!BuildConfig.DEBUG || !installed) return
        nativeTestCrash()
    }
}
