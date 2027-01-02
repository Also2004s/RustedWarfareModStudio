package com.rwmodstudio.feature.engine

import android.content.Context
import android.content.res.AssetManager
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig
import com.corrodinggames.rts.gameFramework.mod.ModInfo
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwx.LegacyAssetBridge
import io.github.rwx.LegacyAssetPaths
import io.github.rwx.RwxSessionController
import io.github.rwx.host.RwxEngineHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * 薄宿主适配层：把「当前打开的单模组」交给 rwx-engine 内的原版 RWX 加载链路
 * （[RwxEngineHost.bootstrap] + [RwxEngineHost.loadSingleMod]）。
 *
 * 本类不实现任何解析 / 校验 / 规则表 / 字段映射：所有单位、配置、错误、警告都来自原版对象
 * （[CustomUnitConfig] / [ModInfo]）。这里只做平台接线：定位模组目录、把 Android AssetManager
 * 包成原版 [LegacyAssetBridge.AssetSource] 提供原版基底资产，耗时操作放到 IO 线程。
 *
 * 唯一宿主差异：只加载一个模组目录（单模组验证），不并发加载其他模组。
 */
object RwxSingleModValidator {

    private data class ModScan(
        val fingerprint: String,
        val preloadedText: Map<String, ByteArray>
    )

    private val cacheLock = Any()
    private var cachedModPath: String? = null
    private var cachedFingerprint: String? = null
    private var cachedResult: RwxModLoadResult? = null

    private fun normalizeFsPath(path: String): String {
        var s = path.replace('\\', '/')
        while (s.contains("//")) s = s.replace("//", "/")
        while (s.length > 1 && s.endsWith("/")) s = s.dropLast(1)
        return s
    }

    /**
     * Reliable invalidation key: every file path + size + mtime, plus actual bytes of small
     * text files (ini/template/txt) so a same-size/same-mtime edit cannot reuse a stale result.
     * Also returns the preloaded text so a cache-miss load doesn't read those files twice.
     */
    private fun scanMod(modDir: File): ModScan {
        val files = ArrayList<File>()
        modDir.walkTopDown().forEach { if (it.isFile) files.add(it) }
        files.sortBy { it.relativeTo(modDir).invariantSeparatorsPath }

        val textFiles = files.filter {
            val name = it.name.lowercase(Locale.ROOT)
            name.endsWith(".ini") || name.endsWith(".template") || name.endsWith(".txt")
        }
        val preloaded = HashMap<String, ByteArray>()
        if (textFiles.isNotEmpty()) {
            val poolSize = minOf(4, maxOf(1, Runtime.getRuntime().availableProcessors()))
            val pool = Executors.newFixedThreadPool(poolSize)
            try {
                val futures = textFiles.map { f ->
                    f to pool.submit(Callable { f.readBytes() })
                }
                for ((file, future) in futures) {
                    try {
                        preloaded[normalizeFsPath(file.absolutePath)] = future.get()
                    } catch (_: Throwable) {
                        // missing/unreadable file: keep metadata-only fingerprint, parser will report it
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        }

        val md = MessageDigest.getInstance("SHA-256")
        for (file in files) {
            val rel = file.relativeTo(modDir).invariantSeparatorsPath
            md.update(("$rel|${file.length()}|${file.lastModified()}|").toByteArray(Charsets.UTF_8))
            val bytes = preloaded[normalizeFsPath(file.absolutePath)]
            if (bytes != null) md.update(bytes) else md.update(0.toByte())
            md.update(10.toByte())
        }
        val fingerprint = "${files.size}:${md.digest().joinToString("") { String.format(Locale.US, "%02x", it) }}"
        return ModScan(fingerprint, preloaded)
    }

    /**
     * 定位模组根目录（含 `mod-info.txt` 的目录）。
     * 优先用传入的 projectRoot；否则从当前文件目录向上查找；都找不到时回退到 projectRoot / 文件所在目录。
     */
    fun resolveModDir(filePath: String, projectRoot: String): File? {
        val roots = mutableListOf<File>()
        if (projectRoot.isNotBlank()) roots.add(File(projectRoot))
        if (filePath.isNotBlank()) File(filePath).parentFile?.let { roots.add(it) }

        for (root in roots) {
            var dir: File? = root
            while (dir != null) {
                if (File(dir, "mod-info.txt").isFile) return dir
                dir = dir.parentFile
            }
        }
        return when {
            projectRoot.isNotBlank() -> File(projectRoot)
            roots.isNotEmpty() -> roots.first()
            else -> null
        }
    }

    /** 局内重载/快速重载后，用原版当前配置表刷新界面持有的单位、错误、警告列表。 */
    fun refreshCurrentResult(base: RwxModLoadResult): RwxModLoadResult {
        val snapshot = RwxEngineHost.snapshotLoadedModResult() ?: return base
        return base.copy(
            modInfo = snapshot.modInfo,
            allConfigs = snapshot.allConfigs,
            activeConfigs = snapshot.activeConfigs,
            errors = snapshot.errors,
            warnings = snapshot.warnings,
            lastErrorMessage = snapshot.lastErrorMessage,
        )
    }

    /**
     * 用原版加载链路加载单个模组。返回结果直接持有原版对象，UI 只读其公共字段。
     *
     * @param filePath    当前打开的 ini 文件路径（用于辅助定位模组根目录）
     * @param projectRoot 模组根目录（含 mod-info.txt）
     */
    /** 回放专用：按顺序加载本次指定的多个本机模组，不影响普通单模组缓存的判定（回放模式下 isLoadedMod 为 false）。 */
    suspend fun loadReplayMods(context: Context, modDirs: List<File>): RwxReplayModLoadResult {
        val dirs = modDirs.map { it.absoluteFile }.filter { it.isDirectory }
        if (dirs.isEmpty()) throw IllegalArgumentException("未找到可加载的模组目录")
        val appContext = context.applicationContext
        withContext(Dispatchers.Main.immediate) {
            RwxSessionController.prepareEngine(appContext)
        }
        return withContext(Dispatchers.IO) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val scans = dirs.map { it to scanMod(it) }
            val preloaded = HashMap<String, ByteArray>()
            for ((_, scan) in scans) preloaded.putAll(scan.preloadedText)
            RwxEngineHost.bootstrap(dirs.first().parentFile, null, AndroidAssetSource(appContext.assets))
            LegacyAssetBridge.beginReadSessions(dirs, preloaded)
            val result = try {
                RwxEngineHost.loadReplayMods(dirs)
            } finally {
                LegacyAssetBridge.endReadSession()
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - t0
            android.util.Log.i(
                "RwxModLoad",
                "loadReplayMods=${elapsed}ms mods=${dirs.size} all=${result.allConfigs.size} active=${result.activeConfigs.size} errors=${result.errors.size} warnings=${result.warnings.size} | ${result.timing}"
            )
            RwxReplayModLoadResult(
                modDirs = dirs,
                modInfos = result.modInfos,
                allConfigs = result.allConfigs,
                activeConfigs = result.activeConfigs,
                errors = result.errors,
                warnings = result.warnings,
            )
        }
    }

    suspend fun loadSingleMod(context: Context, filePath: String, projectRoot: String): RwxModLoadResult {
        val modDir = resolveModDir(filePath, projectRoot)
            ?: throw IllegalStateException("未找到模组目录（缺少 mod-info.txt）")
        val appContext = context.applicationContext
        // 完整原版引擎只初始化一次：先准备 Android 平台桥与共享图形引擎，
        // 再由 RwxEngineHost.bootstrap 走原版 GameEngine.createGameEngine()/GameLogic.init()。
        withContext(Dispatchers.Main.immediate) {
            RwxSessionController.prepareEngine(appContext)
        }
        return withContext(Dispatchers.IO) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val modAbs = modDir.absoluteFile
            val modKey = modAbs.absolutePath
            var scan = scanMod(modAbs)
            val scanMs = android.os.SystemClock.elapsedRealtime() - t0
            val cached = synchronized(cacheLock) {
                if (cachedModPath == modKey && cachedFingerprint == scan.fingerprint && RwxEngineHost.isLoadedMod(modAbs)) {
                    cachedResult
                } else null
            }
            if (cached != null) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.i(
                    "RwxModLoad",
                    "cache-hit loadSingleMod=${elapsed}ms scan=${scanMs}ms dir=${modDir.name} all=${cached.allConfigs.size} active=${cached.activeConfigs.size} errors=${cached.errors.size} warnings=${cached.warnings.size}"
                )
                return@withContext cached
            }

            // storageParent = 模组目录的父目录；原版基底资产经 AssetSource 从 app assets 提供。
            RwxEngineHost.bootstrap(
                modAbs.parentFile,
                null,
                AndroidAssetSource(appContext.assets)
            )
            val tAfterBootstrap = android.os.SystemClock.elapsedRealtime()
            val indexStart = android.os.SystemClock.elapsedRealtime()
            LegacyAssetBridge.beginReadSession(modAbs, scan.preloadedText)
            val indexMs = android.os.SystemClock.elapsedRealtime() - indexStart
            val result = try {
                RwxEngineHost.loadSingleMod(modAbs)
            } finally {
                LegacyAssetBridge.endReadSession()
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - t0
            val bootstrapMs = tAfterBootstrap - t0 - scanMs
            val hostLoadMs = android.os.SystemClock.elapsedRealtime() - tAfterBootstrap
            android.util.Log.i(
                "RwxModLoad",
                "loadSingleMod=${elapsed}ms scan=${scanMs}ms index=${indexMs}ms bootstrap=${bootstrapMs}ms hostLoad=${hostLoadMs}ms dir=${modDir.name} all=${result.allConfigs.size} active=${result.activeConfigs.size} errors=${result.errors.size} warnings=${result.warnings.size} | ${result.timing}"
            )
            val wrapped = RwxModLoadResult(
                modDir = modAbs,
                modInfo = result.modInfo,
                allConfigs = result.allConfigs,
                activeConfigs = result.activeConfigs,
                errors = result.errors,
                warnings = result.warnings,
                lastErrorMessage = result.lastErrorMessage,
                timing = "index=${indexMs}ms | ${result.timing}"
            )
            synchronized(cacheLock) {
                cachedModPath = modKey
                cachedFingerprint = scan.fingerprint
                cachedResult = wrapped
            }
            wrapped
        }
    }
}

/** 回放专用多模组加载结果：直接持有原版 ModInfo / CustomUnitConfig。 */
data class RwxReplayModLoadResult(
    val modDirs: List<File>,
    val modInfos: List<ModInfo>,
    val allConfigs: List<CustomUnitConfig>,
    val activeConfigs: List<CustomUnitConfig>,
    val errors: List<String>,
    val warnings: List<String>,
)

/** 原版加载结果的薄包装，直接持有 rwx-engine 内的原版对象。 */
data class RwxModLoadResult(
    val modDir: File,
    val modInfo: ModInfo,
    val allConfigs: List<CustomUnitConfig>,
    val activeConfigs: List<CustomUnitConfig>,
    val errors: List<String>,
    val warnings: List<String>,
    val lastErrorMessage: String?,
    val timing: String = ""
)

/**
 * Android AssetManager → 原版 [LegacyAssetBridge.AssetSource] 适配。
 * 仅做路径拼接与流包装，不含任何游戏规则。请求路径是相对原版基底根的相对路径
 * （如 `units/common.ini`、`tilesets/xxx.png`），映射到 assets 内的 `engine/vanilla/<path>`。
 */
private class AndroidAssetSource(
    private val assets: AssetManager
) : LegacyAssetBridge.AssetSource {

    private val listCache = HashMap<String, Array<String>>()
    private val existsCache = HashMap<String, Boolean>()
    private val lengthCache = HashMap<String, Long>()

    private fun assetPath(path: String): String = LegacyAssetPaths.vanilla(path)

    override fun list(prefix: String): Array<String> {
        listCache[prefix]?.let { return it.clone() }
        val result = try {
            assets.list(assetPath(prefix)) ?: emptyArray()
        } catch (e: Exception) {
            emptyArray()
        }
        listCache[prefix] = result.clone()
        return result
    }

    override fun exists(path: String): Boolean {
        existsCache[path]?.let { return it }
        val result = try {
            assets.open(assetPath(path)).use { it.available() > 0 }
        } catch (e: Exception) {
            false
        }
        existsCache[path] = result
        return result
    }

    override fun length(path: String): Long {
        lengthCache[path]?.let { return it }
        val result = try {
            assets.open(assetPath(path)).use { it.available().toLong() }
        } catch (e: Exception) {
            -1L
        }
        lengthCache[path] = result
        return result
    }

    override fun open(path: String): AssetInputStream? {
        return try {
            val stream = assets.open(assetPath(path))
            AssetInputStream(stream, path, path)
        } catch (e: Exception) {
            null
        }
    }
}
