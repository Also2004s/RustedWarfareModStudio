package com.rwmodstudio

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.core.content.FileProvider
import com.rwmodstudio.core.RwmodPaths
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 崩溃报告：只把真正的崩溃写入待显示报告（Java/Kotlin 未捕获异常、Android 11+ 系统确认的
 * 原生崩溃/崩溃信号），不再把普通退出、系统回收或用户强杀当成崩溃报告。
 *
 * 日志保留：
 * - runtime_log.txt 只记录本次进程会话；进程启动时先把上一次会话日志归档到 last_session_log.txt。
 * - 每次确认崩溃时，把「本次崩溃日志 + 上一次同版本崩溃日志」去重合并进报告；
 *   再把本次日志保存为 previous_crash_log.txt，供下一次崩溃使用。
 */
object CrashReporter {
    private const val CRASH_DIR = "crash"
    private const val PENDING_FILE = "pending_crash.txt"
    private const val LAST_FILE = "last_crash.txt"
    private const val RUNTIME_LOG_FILE = "runtime_log.txt"
    private const val LAST_SESSION_LOG_FILE = "last_session_log.txt"
    private const val LAST_SESSION_VERSION_FILE = "last_session_version.txt"
    private const val PREVIOUS_CRASH_LOG_FILE = "previous_crash_log.txt"
    private const val PREVIOUS_CRASH_VERSION_FILE = "previous_crash_version.txt"
    private const val EXIT_HANDLED_FILE = "exit_handled.txt"
    private const val MAX_REPORT_CHARS = 100_000
    private const val RUNTIME_LOG_MAX_CHARS = 30_000
    private const val LOGCAT_MAX_CHARS = 40_000
    private val handled = AtomicBoolean(false)

    @Volatile
    private var currentStage: String = "应用运行中"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var sessionStarted: Boolean = false

    private fun enabled(): Boolean = com.rwmodstudio.core.SettingsManager.devCrashReport

    fun setStage(stage: String) {
        currentStage = stage
        if (enabled()) log("stage=$stage")
    }

    /** 追加一条应用事件日志到本次会话日志。 */
    @Synchronized
    fun log(event: String) {
        if (!enabled()) return
        val ctx = appContext ?: return
        appendRuntimeLog(ctx, event)
    }

    private fun appendRuntimeLog(context: Context, event: String) {
        runCatching {
            val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val line = "$time [T${Thread.currentThread().id}] $event\n"
            val file = File(crashDir(context), RUNTIME_LOG_FILE)
            val old = if (file.isFile) file.readText() else ""
            val combined = old + line
            if (combined.length > RUNTIME_LOG_MAX_CHARS) {
                file.writeText(combined.takeLast(RUNTIME_LOG_MAX_CHARS))
            } else {
                file.appendText(line)
            }
        }
    }

    fun install(app: Application) {
        if (!isMainProcess(app)) return
        appContext = app.applicationContext
        // 新进程启动：上次进程日志归档，本次会话从空日志开始。
        archivePreviousRuntimeLog(app)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (!enabled()) {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    runCatching { Process.killProcess(Process.myPid()) }
                    runCatching { System.exit(10) }
                }
                return@setDefaultUncaughtExceptionHandler
            }
            if (handled.compareAndSet(false, true)) {
                val ctx = appContext ?: app
                runCatching {
                    appendRuntimeLog(ctx, "uncaught exception on ${thread.name}: ${throwable.javaClass.name}: ${throwable.message}")
                    val currentLog = readRuntimeLog(ctx)
                    val report = buildReport(ctx, thread, throwable, currentLog)
                    savePending(ctx, report)
                    rememberCrashLogForNextTime(ctx, currentLog)
                    android.util.Log.e("RWCrash", report.take(MAX_REPORT_CHARS))
                }
                // 同步落盘后结束异常进程，下次启动由主界面进入崩溃报告页。
                runCatching { Process.killProcess(Process.myPid()) }
                runCatching { System.exit(10) }
            } else {
                previous?.uncaughtException(thread, throwable)
            }
        }
        var startedCount = 0
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (startedCount == 0 && enabled()) {
                    log("app foreground: ${activity.javaClass.simpleName}")
                }
                startedCount++
            }

            override fun onActivityStopped(activity: Activity) {
                startedCount = (startedCount - 1).coerceAtLeast(0)
                if (startedCount == 0 && enabled()) {
                    log("app background: ${activity.javaClass.simpleName}")
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun archivePreviousRuntimeLog(context: Context) {
        val runtime = File(crashDir(context), RUNTIME_LOG_FILE)
        if (!runtime.isFile) return
        val content = runCatching { runtime.readText() }.getOrDefault("")
        if (content.isNotBlank()) {
            writeFile(context, LAST_SESSION_LOG_FILE, content)
            writeFile(context, LAST_SESSION_VERSION_FILE, currentVersion(context))
        }
        runCatching { runtime.delete() }
    }

    private fun isMainProcess(context: Context): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }.getOrNull()
        } else {
            null
        }
        if (processName != null) return processName == context.packageName
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = am.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }
            info == null || info.processName == context.packageName
        }.getOrDefault(true)
    }

    private fun buildReport(context: Context, thread: Thread, throwable: Throwable, currentLog: String): String {
        val stack = StringWriter().also { writer ->
            throwable.printStackTrace(PrintWriter(writer))
        }.toString()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        return buildString {
            appendLine("时间: $time")
            appendLine("版本: ${currentVersion(context)}")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("线程: ${thread.name} (id=${thread.id})")
            appendLine("阶段: $currentStage")
            appendLine()
            appendLine(appLogSection(context, currentLog))
            val logcat = collectSystemLogcat(900)
            if (logcat.isNotBlank()) {
                appendLine()
                appendLine("---- 系统 logcat ----")
                appendLine(logcat)
            }
            appendLine()
            appendLine("---- 异常堆栈 ----")
            append(stack)
        }
    }

    fun prepareReport(context: Context, report: String): String {
        if (report.contains("---- 应用事件日志")) return report
        val current = readLatestSessionLog(context).ifBlank { readRuntimeLog(context) }
        return buildString {
            appendLine(report)
            appendLine()
            appendLine(appLogSection(context, current))
        }
    }

    /** 应用事件日志：本次日志 + 上一次同版本崩溃日志，按行去重合并。 */
    private fun appLogSection(context: Context, currentLog: String): String {
        val previousLog = readPreviousCrashLogIfSameVersion(context)
        val merged = mergeLogsDeduplicated(currentLog, previousLog)
        val title = if (previousLog.isNotBlank()) {
            "---- 应用事件日志（本次 + 上次崩溃，去重） ----"
        } else {
            "---- 应用事件日志 ----"
        }
        return buildString {
            appendLine(title)
            appendLine(merged.ifBlank { "（无）" })
        }
    }

    private fun readPreviousCrashLogIfSameVersion(context: Context): String {
        val version = readFile(context, PREVIOUS_CRASH_VERSION_FILE).trim()
        if (version.isBlank() || version != currentVersion(context)) return ""
        return readFile(context, PREVIOUS_CRASH_LOG_FILE)
    }

    private fun mergeLogsDeduplicated(vararg logs: String): String {
        val seen = HashSet<String>()
        val merged = ArrayList<String>()
        for (log in logs) {
            if (log.isBlank()) continue
            for (raw in log.lineSequence()) {
                val line = raw.trimEnd()
                if (line.isBlank()) continue
                if (seen.add(line)) merged.add(line)
            }
        }
        val text = merged.joinToString("\n")
        val limit = RUNTIME_LOG_MAX_CHARS * 2
        return if (text.length > limit) text.takeLast(limit) else text
    }

    private fun rememberCrashLogForNextTime(context: Context, currentLog: String) {
        writeFile(context, PREVIOUS_CRASH_LOG_FILE, currentLog)
        writeFile(context, PREVIOUS_CRASH_VERSION_FILE, currentVersion(context))
    }

    private fun readRuntimeLog(context: Context): String = readFile(context, RUNTIME_LOG_FILE)

    private fun readLatestSessionLog(context: Context): String = readFile(context, LAST_SESSION_LOG_FILE)

    private fun readFile(context: Context, name: String): String {
        val file = File(crashDir(context), name)
        if (!file.isFile) return ""
        return runCatching { file.readText() }.getOrDefault("")
    }

    private fun writeFile(context: Context, name: String, text: String) {
        runCatching { File(crashDir(context), name).writeText(text) }
    }

    private fun currentVersion(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "未知"

    /** 尽力抓取系统 logcat；无权限或超时则返回空，不影响应用事件日志。 */
    private fun collectSystemLogcat(timeoutMs: Long): String {
        return runCatching {
            val process = ProcessBuilder("logcat", "-d", "-t", "600", "-v", "threadtime")
                .redirectErrorStream(true)
                .start()
            try {
                if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    return@runCatching ""
                }
                val text = BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    reader.readText()
                }
                if (text.isBlank() ||
                    text.contains("Permission denied", ignoreCase = true) ||
                    text.contains("couldn't open", ignoreCase = true)
                ) {
                    ""
                } else {
                    text.takeLast(LOGCAT_MAX_CHARS)
                }
            } finally {
                runCatching { process.destroy() }
            }
        }.getOrDefault("")
    }

    private fun crashDir(context: Context): File =
        File(context.filesDir, CRASH_DIR).also { runCatching { it.mkdirs() } }

    @Synchronized
    private fun savePending(context: Context, report: String) {
        writeFile(context, PENDING_FILE, report)
        writeFile(context, LAST_FILE, report)
    }

    fun readPending(context: Context): String? {
        if (!enabled()) return null
        val file = File(crashDir(context), PENDING_FILE)
        if (!file.isFile) return null
        return runCatching { file.readText().takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun clearPending(context: Context) {
        runCatching { File(crashDir(context), PENDING_FILE).delete() }
    }

    /** 记录本次会话已启动；用于新进程日志初始化。 */
    @Synchronized
    fun beginSession(context: Context) {
        if (!enabled()) return
        if (sessionStarted) return
        sessionStarted = true
        log("session marker created")
    }

    data class SystemExitReport(val timestamp: Long, val report: String)

    /**
     * 启动时统一取崩溃报告：先看 Java 崩溃 pending；没有再看 Android 11+ 系统退出记录，
     * 只有系统确认的真正崩溃才生成报告并写入 pending。
     */
    fun consumeStartupReport(context: Context): String? {
        if (!enabled()) {
            NativeCrashCapture.clearDumps(context)
            return null
        }
        readPending(context)?.let {
            // 已经有一个待显示的崩溃报告（通常是 Java 崩溃或上次尚未消费的），
            // 清掉更早的原生现场文件，避免下次重复弹出旧崩溃。
            NativeCrashCapture.clearDumps(context)
            return prepareReport(context, it)
        }
        consumeNativeDump(context)?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val info = findGenuineSystemExit(context) ?: return null
        val currentLog = readLatestSessionLog(context)
        val report = buildSystemExitReportText(context, info, currentLog)
        savePending(context, report)
        rememberCrashLogForNextTime(context, currentLog)
        markSystemExitReportHandled(context, info.timestamp)
        return report
    }

    private data class NativeMapSegment(
        val start: Long,
        val end: Long,
        val perms: String,
        val offset: Long,
        val path: String,
    )

    private fun parseNativeHex(text: String): Long? = runCatching {
        text.removePrefix("0x").removePrefix("0X").toLong(16)
    }.getOrNull()

    private fun parseNativeMapLine(line: String): NativeMapSegment? {
        val parts = line.trim().split(' ').filter { it.isNotEmpty() }
        if (parts.size < 5) return null
        val range = parts[0].split('-')
        if (range.size != 2) return null
        val start = parseNativeHex(range[0]) ?: return null
        val end = parseNativeHex(range[1]) ?: return null
        val offset = parseNativeHex(parts[2]) ?: 0L
        val path = if (parts.size > 5) parts.subList(5, parts.size).joinToString(" ") else ""
        return NativeMapSegment(start, end, parts[1], offset, path)
    }

    private fun resolveNativeFrame(pc: Long, maps: List<NativeMapSegment>): String {
        val map = maps.firstOrNull { pc >= it.start && pc < it.end } ?: return "未知模块"
        val rel = (pc - map.start) + map.offset
        val label = when {
            map.path.isBlank() -> "[匿名内存]"
            map.path.startsWith("[") -> map.path
            else -> map.path.substringAfterLast('/').ifBlank { map.path }
        }
        return "$label + 0x${java.lang.Long.toHexString(rel)}"
    }

    private fun nativeSignalHint(signalName: String): String = when (signalName) {
        "SIGABRT" -> "进程中止（断言失败、C++ 异常或主动 abort）"
        "SIGSEGV" -> "非法内存访问（空指针、越界或释放后使用）"
        "SIGBUS" -> "总线错误（未对齐访问或内存映射失效）"
        "SIGILL" -> "非法指令"
        "SIGFPE" -> "算术异常（如除零）"
        "SIGTRAP" -> "调试陷阱"
        "SIGSYS" -> "非法系统调用"
        else -> "未知崩溃信号"
    }

    /** 读取并消费应用自捕获的原生崩溃现场文件，生成与现有崩溃页一致的中文报告。 */
    private fun consumeNativeDump(context: Context): String? {
        val dumps = NativeCrashCapture.listDumps(context)
        val latest = dumps.firstOrNull() ?: return null
        val raw = runCatching { latest.readText() }.getOrDefault("")
        NativeCrashCapture.clearDumps(context)
        if (raw.isBlank()) return null

        val fields = HashMap<String, String>()
        val frames = ArrayList<Long>()
        val maps = ArrayList<NativeMapSegment>()
        var inMaps = false
        for (line in raw.lineSequence()) {
            if (!inMaps) {
                if (line == "--maps--") {
                    inMaps = true
                    continue
                }
                val idx = line.indexOf('=')
                if (idx <= 0) continue
                val key = line.substring(0, idx)
                val value = line.substring(idx + 1)
                if (key == "frame") {
                    parseNativeHex(value)?.let { frames.add(it) }
                } else {
                    fields[key] = value
                }
            } else {
                parseNativeMapLine(line)?.let { maps.add(it) }
            }
        }
        val timeSec = fields["time_sec"]?.toLongOrNull() ?: 0L
        val time = if (timeSec > 0) {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date(timeSec * 1000L))
        } else {
            "未知"
        }
        val sigNum = fields["signal"]?.toIntOrNull() ?: 0
        val sigName = fields["signal_name"] ?: "SIGUNKNOWN"
        val pid = fields["pid"] ?: "?"
        val tid = fields["tid"] ?: "?"
        val threadName = fields["thread_name"]?.takeIf { it.isNotBlank() } ?: "未知"
        val currentLog = readLatestSessionLog(context)
        val report = buildString {
            appendLine("时间: $time")
            appendLine("版本: ${currentVersion(context)}")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("退出原因: 原生层崩溃（应用自捕获）")
            appendLine("信号: $sigName ($sigNum) - ${nativeSignalHint(sigName)}")
            appendLine("错误码: si_code=${fields["code"] ?: "?"}")
            appendLine("出错地址: ${fields["fault_addr"] ?: "0x0"}")
            appendLine("进程: pid=$pid, tid=$tid")
            appendLine("线程: $threadName")
            appendLine("阶段: $currentStage")
            appendLine()
            appendLine("---- 应用原生调用栈 ----")
            if (frames.isEmpty()) {
                appendLine("（未采集到调用地址）")
            } else {
                frames.forEachIndexed { index, pc ->
                    appendLine("#%02d 0x%x  %s".format(index, pc, resolveNativeFrame(pc, maps)))
                }
            }
            appendLine()
            appendLine("---- 崩溃瞬间内存模块（可执行映射） ----")
            val execMaps = maps.filter { it.perms.contains('x') }.take(80)
            if (execMaps.isEmpty()) {
                appendLine("（未采集到内存映射）")
            } else {
                for (m in execMaps) {
                    appendLine("0x%x-0x%x %s %s".format(m.start, m.end, m.perms, m.path.ifBlank { "[匿名内存]" }))
                }
            }
            appendLine()
            appendLine(appLogSection(context, currentLog))
        }
        savePending(context, report)
        rememberCrashLogForNextTime(context, currentLog)
        markSystemExitReportHandled(context, System.currentTimeMillis())
        return report
    }

    /** 首次启用时把当前已有的系统退出记录设为已读基线，避免把历史记录当新崩溃弹出。 */
    fun ensureExitBaseline(context: Context) {
        if (!enabled()) return
        val file = File(crashDir(context), EXIT_HANDLED_FILE)
        if (file.exists()) return
        val now = System.currentTimeMillis()
        val latest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            latestSystemExitTimestamp(context)
        } else {
            0L
        }
        markSystemExitReportHandled(context, maxOf(now, latest))
    }

    /** 开发者模式重新打开崩溃报告时调用：从当前时间重新开始记录。 */
    fun resetExitBaseline(context: Context) {
        if (!enabled()) return
        val now = System.currentTimeMillis()
        val latest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            latestSystemExitTimestamp(context)
        } else {
            0L
        }
        markSystemExitReportHandled(context, maxOf(now, latest))
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun latestSystemExitTimestamp(context: Context): Long = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.getHistoricalProcessExitReasons(context.packageName, 0, 10)
            .orEmpty()
            .filter { it.processName == context.packageName }
            .maxOfOrNull { it.timestamp } ?: 0L
    }.getOrDefault(0L)

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun findGenuineSystemExit(context: Context): android.app.ApplicationExitInfo? = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val handledAt = File(crashDir(context), EXIT_HANDLED_FILE)
            .takeIf { it.isFile }
            ?.let { runCatching { it.readText().trim().toLong() }.getOrNull() }
            ?: 0L
        am.getHistoricalProcessExitReasons(context.packageName, 0, 10)
            .orEmpty()
            .filter { it.processName == context.packageName }
            .filter { it.timestamp > handledAt }
            .filter { isGenuineCrash(it) }
            .maxByOrNull { it.timestamp }
    }.getOrNull()

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private fun buildSystemExitReportText(
        context: Context,
        info: android.app.ApplicationExitInfo,
        currentLog: String,
    ): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date(info.timestamp))
        val trace = runCatching {
            info.traceInputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull().orEmpty().trim().takeLast(80_000)
        return buildString {
            appendLine("时间: $time")
            appendLine("版本: ${currentVersion(context)}")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("进程: ${info.processName} (pid=${info.pid})")
            appendLine("退出原因: ${reasonName(info.reason)} (code=${info.reason})")
            appendLine("描述: ${info.description ?: "（无）"}")
            appendLine("状态: status=${info.status}, importance=${info.importance}")
            appendLine()
            appendLine(appLogSection(context, currentLog))
            appendLine()
            appendLine("---- 系统保存的退出 trace / tombstone ----")
            appendLine(trace.ifBlank { "（系统未提供 trace）" })
        }
    }

    @Suppress("NewApi")
    private fun isGenuineCrash(info: android.app.ApplicationExitInfo): Boolean = when (info.reason) {
        android.app.ApplicationExitInfo.REASON_CRASH,
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> true
        android.app.ApplicationExitInfo.REASON_SIGNALED -> isCrashSignal(info.status)
        else -> false
    }

    /** 只有这些信号才算崩溃终止；SIGKILL/SIGTERM 等系统或用户杀进程不算。 */
    private fun isCrashSignal(signal: Int): Boolean = when (signal) {
        4,  // SIGILL
        5,  // SIGTRAP
        6,  // SIGABRT
        7,  // SIGBUS
        8,  // SIGFPE
        11, // SIGSEGV
        31  // SIGSYS
        -> true
        else -> false
    }

    @Suppress("NewApi")
    private fun reasonName(reason: Int): String = when (reason) {
        android.app.ApplicationExitInfo.REASON_CRASH -> "Java/Kotlin 未捕获异常崩溃"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生层崩溃"
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR 无响应"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "被崩溃信号终止"
        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失败"
        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖进程死亡"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足被杀"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "用户主动退出"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "用户强制停止"
        else -> "其他"
    }

    /** 把当前崩溃报告写成 txt 文件并通过系统分享面板发出；文件不可用时退回纯文本分享。 */
    fun shareReport(context: Context, report: String) {
        val chooser = runCatching {
            val name = "crash_report_" +
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date()) + ".txt"
            val file = File(RwmodPaths.shareDir, name)
            file.writeText(report)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "崩溃报告")
                clipData = ClipData.newUri(context.contentResolver, "崩溃报告", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(intent, "分享崩溃报告")
        }.getOrNull()
        if (chooser != null) {
            runCatching { context.startActivity(chooser) }.onFailure {
                shareReportAsText(context, report)
            }
        } else {
            shareReportAsText(context, report)
        }
    }

    private fun shareReportAsText(context: Context, report: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "崩溃报告")
                putExtra(Intent.EXTRA_TEXT, report)
            }
            val chooser = Intent.createChooser(send, "分享崩溃报告")
            if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }
    }

    fun clearAllReports(context: Context) {
        sessionStarted = false
        runCatching {
            // 保留 native 子目录本身：C 层保存的是该目录的 fd，删目录会让后续原生现场写不进去。
            clearDirectoryContents(crashDir(context))
        }
    }

    private fun clearDirectoryContents(dir: File) {
        dir.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                clearDirectoryContents(file)
            } else {
                runCatching { file.delete() }
            }
        }
    }

    fun markSystemExitReportHandled(context: Context, timestamp: Long) {
        if (timestamp <= 0L) return
        writeFile(context, EXIT_HANDLED_FILE, timestamp.toString())
    }

    /** 处理完 Java 崩溃报告后，把系统里同一次崩溃产生的退出记录也标成已读，避免下次再弹。 */
    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    fun markLatestSystemExitHandled(context: Context) {
        if (!enabled()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val handledAt = File(crashDir(context), EXIT_HANDLED_FILE)
                .takeIf { it.isFile }
                ?.let { runCatching { it.readText().trim().toLong() }.getOrNull() }
                ?: 0L
            val latest = latestSystemExitTimestamp(context)
            markSystemExitReportHandled(context, maxOf(handledAt, latest))
        }
    }
}
