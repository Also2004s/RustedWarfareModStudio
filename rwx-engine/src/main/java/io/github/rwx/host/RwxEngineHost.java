package io.github.rwx.host;

import com.corrodinggames.rts.game.GameLogic;
import com.corrodinggames.rts.game.PlayerTeam;
import com.corrodinggames.rts.game.units.BaseUnit;
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig;
import com.corrodinggames.rts.game.units.custom.CustomUnitConfigParser;
import com.corrodinggames.rts.gameFramework.GameEngine;
import com.corrodinggames.rts.gameFramework.SettingsEngine;
import com.corrodinggames.rts.gameFramework.audio.SoundEngine;
import com.corrodinggames.rts.gameFramework.effects.EffectManager;
import com.corrodinggames.rts.gameFramework.graphics.GraphicsBackendCapabilities;
import com.corrodinggames.rts.gameFramework.graphics.GraphicsEngine;
import com.corrodinggames.rts.gameFramework.graphics.Texture;
import com.corrodinggames.rts.gameFramework.mod.ModInfo;
import com.corrodinggames.rts.gameFramework.mod.ModManager;
import com.corrodinggames.rts.gameFramework.ui.GameUI;
import com.corrodinggames.rts.gameFramework.utility.AssetIndex;
import io.github.rwx.LegacyAssetBridge;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Host wiring for the single-mod verification path.
 *
 * Everything in this class is platform/session glue only. All parsing, merging, validation,
 * inheritance and unit-loading rules are executed by the untouched original RWX classes.
 */
public final class RwxEngineHost {
    private static boolean engineReady = false;
    private static String bootstrapFailure = null;
    private static GraphicsEngine hostGraphics = null;
    private static volatile File loadedModDir = null;
    private static volatile ModInfo loadedModInfo = null;
    private static volatile String lastReloadError = null;
    private static volatile String lastReloadReport = "";
    private static final java.util.concurrent.atomic.AtomicLong reloadRevision =
            new java.util.concurrent.atomic.AtomicLong(0);
    private static final Map<String, Long> quickStamps = new HashMap<>();

    /** True when the engine's live single-mod config tables still belong to this exact directory. */
    public static boolean isLoadedMod(File modDir) {
        if (modDir == null || loadedModDir == null) return false;
        return loadedModDir.getAbsolutePath().equals(modDir.getAbsolutePath());
    }

    private RwxEngineHost() {}

    public static final class LoadResult {
        public final ModInfo modInfo;
        public final List<CustomUnitConfig> allConfigs;
        public final List<CustomUnitConfig> activeConfigs;
        public final String lastErrorMessage;
        public final List<String> errors;
        public final List<String> warnings;
        public final String timing;

        LoadResult(ModInfo modInfo, List<CustomUnitConfig> allConfigs, List<CustomUnitConfig> activeConfigs,
                   String lastErrorMessage, String timing) {
            this.modInfo = modInfo;
            this.allConfigs = Collections.unmodifiableList(allConfigs);
            this.activeConfigs = Collections.unmodifiableList(activeConfigs);
            this.lastErrorMessage = lastErrorMessage;
            this.errors = Collections.unmodifiableList(new ArrayList<>(modInfo.errors));
            this.warnings = Collections.unmodifiableList(new ArrayList<>(modInfo.warnings));
            this.timing = timing;
        }
    }

    /** Headless texture stub: no decoding and no game rules, only non-zero dimensions required by original checks. */
    public static final class HeadlessTexture extends Texture {
        public HeadlessTexture() { p = 64; q = 64; r = 64; s = 64; }
        @Override public boolean A() { return true; }
        @Override public void z() {}
        @Override public void a(boolean z) {}
    }

    private static Object defaultValue(Class<?> rt, GraphicsEngine self) {
        if (rt == void.class) return null;
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == float.class) return 0f;
        if (rt == double.class) return 0d;
        if (rt == Texture.class) return new HeadlessTexture();
        if (rt == GraphicsBackendCapabilities.class) {
            return new GraphicsBackendCapabilities(0, 0, 0, false, true, true, false, false);
        }
        if (rt == GraphicsEngine.class) return self;
        return null;
    }

    private static GraphicsEngine createHeadlessGraphics() {
        final GraphicsEngine[] holder = new GraphicsEngine[1];
        GraphicsEngine proxy = (GraphicsEngine) Proxy.newProxyInstance(
                GraphicsEngine.class.getClassLoader(),
                new Class<?>[]{GraphicsEngine.class},
                (p, m, a) -> defaultValue(m.getReturnType(), holder[0]));
        holder[0] = proxy;
        return proxy;
    }

    /**
     * Boots the original RWX static game context once per process.
     *
     * @param storageParent parent directory that contains the selected mod folder
     * @param vanillaAssetsRoot optional filesystem root containing original RWX `units/` assets
     * @param assetSource optional platform asset source (e.g. Android AssetManager wrapper)
     */
    public static synchronized void bootstrap(File storageParent, File vanillaAssetsRoot,
                                             LegacyAssetBridge.AssetSource assetSource) {
        LegacyAssetBridge.setStorageRoot(storageParent);
        LegacyAssetBridge.clearFallbackRoots();
        LegacyAssetBridge.setAssetSource(assetSource);
        if (vanillaAssetsRoot != null) LegacyAssetBridge.addFallbackRoot(vanillaAssetsRoot);
        if (engineReady) return;
        if (bootstrapFailure != null) {
            throw new IllegalStateException("原版引擎初始化此前已失败（" + bootstrapFailure + "）");
        }

        // Android host: prepareEngineGlobals() has already installed the Android PlatformBridge
        // and the shared AndroidGraphicsEngine. Run the original GameEngine.createGameEngine()
        // once so GameLogic.init() initializes MusicManager/SoundEngine/EffectManager/GameUI
        // exactly as the original app does. Validation and the demo session then reuse this
        // single initialized GameEngine instance (no partial 'new GameLogic()' host state).
        if (isRealAndroidRuntime()) {
            String step = "GameEngine.createGameEngine";
            try {
                if (GameEngine.graphicsEngine == null) {
                    throw new IllegalStateException("Android 图形引擎尚未准备（缺少 prepareEngineGlobals）");
                }
                GameEngine ge = GameEngine.createGameEngine(null);
                if (!ge.isInitialized) {
                    step = "GameLogic.init";
                    ge.init();
                }
                engineReady = true;
                return;
            } catch (Throwable t) {
                bootstrapFailure = step + ": " + t;
                throw new IllegalStateException("原版引擎初始化失败（" + step + "）：" + t, t);
            }
        }

        String step = "new GameLogic";
        try {
            new GameLogic();
            step = "getInstance";
            GameEngine ge = GameEngine.getInstance();
            step = "ModManager";
            ge.modManager = new ModManager();
            step = "SettingsEngine";
            ge.settingsEngine = SettingsEngine.getInstance();
            step = "AssetIndex";
            ge.assetIndex = new AssetIndex();
            ge.assetIndex.buildIndex();
            step = "GameUI";
            ge.gameUI = new GameUI();
            step = "EffectManager";
            ge.effectManager = new EffectManager();
            step = "SoundEngine";
            ge.soundEngine = new SoundEngine();
            step = "GraphicsEngine";
            hostGraphics = createHeadlessGraphics();
            ge.renderGraphicsEngine = hostGraphics;
            // On real Android the rendering session completes the original GameLogic.init()
            // later (with Android GraphicsEngine/Audio). Do not pre-load the static sound
            // factory here or its single original SoundThread would be started twice.
            step = "soundEngine.loadSounds";
            ge.soundEngine.loadSounds();
            step = "effectManager.loadContent";
            ge.effectManager.loadContent();
            step = "BaseUnit.loadAllUnits";
            BaseUnit.loadAllUnits();
            engineReady = true;
        } catch (Throwable t) {
            bootstrapFailure = step + ": " + t;
            throw new IllegalStateException("原版引擎初始化失败（" + step + "）：" + t, t);
        }
    }

    public static boolean isReady() { return engineReady; }

    /** True only on an Android ART/Dalvik runtime (false for the desktop JVM test harness). */
    private static boolean isRealAndroidRuntime() {
        String vm = System.getProperty("java.vm.name", "");
        String vendor = System.getProperty("java.vendor", "");
        return vm.contains("Dalvik") || vm.contains("ART") || vendor.contains("Android");
    }

    public static GraphicsEngine headlessGraphics() { return hostGraphics; }

    /** Resets only the mod-scoped original static registries between reloads (single-mod host session). */
    private static void resetModRegistries() {
        synchronized (CustomUnitConfig.allConfigs) {
            CustomUnitConfig.allConfigs.clear();
        }
        CustomUnitConfig.activeConfigs.clear();
        CustomUnitConfig.configsById.clear();
        CustomUnitConfig.unitTypeOverrides.clear();
        CustomUnitConfig.validUnitsForSync = null;
        // Mirror the original mod reload reset in CustomUnitConfigParser (totalUnitFilesLoaded/
        // totalModUnitFilesLoaded = 0 and modManager.clearInvalidMods()) before re-reading mods.
        try {
            java.lang.reflect.Field unitCount = CustomUnitConfigParser.class.getDeclaredField("totalUnitFilesLoaded");
            unitCount.setAccessible(true);
            unitCount.setInt(null, 0);
            java.lang.reflect.Field modUnitCount = CustomUnitConfigParser.class.getDeclaredField("totalModUnitFilesLoaded");
            modUnitCount.setAccessible(true);
            modUnitCount.setInt(null, 0);
        } catch (Throwable ignored) {
        }
        try {
            GameEngine ge = GameEngine.getInstance();
            if (ge != null && ge.modManager != null) ge.modManager.clearInvalidMods();
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Field f = CustomUnitConfigParser.class.getDeclaredField("iniCache");
            f.setAccessible(true);
            Object cache = f.get(null);
            if (cache != null) {
                synchronized (cache) { ((java.util.Map<?, ?>) cache).clear(); }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Loads exactly one mod folder through the original RWX loader:
     * CustomUnitConfigParser.readAllCustomUnitConfigs + enableAllCustomUnits.
     * No additional parsing or validation rules are applied by the host.
     */
    public static synchronized LoadResult loadSingleMod(File modDir) {
        if (!engineReady) {
            throw new IllegalStateException("必须先调用 RwxEngineHost.bootstrap");
        }
        File parent = modDir.getAbsoluteFile().getParentFile();
        LegacyAssetBridge.setStorageRoot(parent);
        com.corrodinggames.rts.gameFramework.file.FileHelper.resetIoDiag();
        long tStart = System.nanoTime();
        quickStamps.clear();
        resetModRegistries();
        long tAfterReset = System.nanoTime();

        String dirName = modDir.getName();
        // Android FileHelper treats any relative path as an abstract asset-index path; the mod lives
        // on the real filesystem, so the Android host passes its absolute path (off-Android host
        // keeps the relative storage-root name used by the local test harness).
        boolean androidHost = isRealAndroidRuntime();
        // Android's MergedFileLoader only dispatches directly to the internal loader when the
        // path carries its [INTERNAL-PATH]/ tag.  A plain absolute path falls through to the
        // merged branch and every listed entry gets a "[INTERNAL-PATH]/" prefix prepended, so
        // the original parser can never match "all-units.template" at the mod root (and its
        // global_resource sections are lost).  Prefix the anchor path with that original tag:
        // fixPath() strips it back to the real absolute path, while listDir() returns raw names.
        String modPath = androidHost
                ? "/[INTERNAL-PATH]/" + modDir.getAbsolutePath()
                : dirName;
        ModInfo modInfo = new ModInfo();
        modInfo.dirName = dirName;
        modInfo.path = modPath;
        modInfo.sourceFolder = modPath;
        modInfo.title = dirName;
        modInfo.name = dirName;
        modInfo.uuid = dirName;
        modInfo.disabled = false;

        // Same order as original readAllCustomUnitConfigs(): core assets' vanilla "units" are
        // loaded first, then mods. The only host difference is that exactly one mod follows.
        String vanillaUnits = com.corrodinggames.rts.gameFramework.file.FileHelper.mapPath("units");
        CustomUnitConfigParser.readAllCustomUnitConfigs(vanillaUnits, 1, false, null, vanillaUnits, null);
        long tAfterVanilla = System.nanoTime();

        // Reporting-only host snapshot: vanilla base definitions are loaded so mod units can
        // inherit/override them, but the probe/reload result must report the mod-scoped configs
        // only (matches the single-mod verification baseline). Game-rule loading is unchanged.
        Set<CustomUnitConfig> vanillaConfigs = new HashSet<>(CustomUnitConfig.allConfigs);

        CustomUnitConfigParser.readAllCustomUnitConfigs(modPath, 2, true, modInfo, modPath, null);
        long tAfterModRead = System.nanoTime();
        String modPhases = snapshotPhaseTimings();
        String lastError = CustomUnitConfigParser.enableAllCustomUnits(true);
        long tAfterEnable = System.nanoTime();

        ArrayList<CustomUnitConfig> all = new ArrayList<>();
        ArrayList<CustomUnitConfig> active = new ArrayList<>();
        for (CustomUnitConfig c : CustomUnitConfig.allConfigs) {
            if (!vanillaConfigs.contains(c)) all.add(c);
        }
        for (CustomUnitConfig c : CustomUnitConfig.activeConfigs) {
            if (!vanillaConfigs.contains(c)) active.add(c);
        }
        long tEnd = System.nanoTime();
        String timing = "total=" + msBetween(tStart, tEnd)
                + " reset=" + msBetween(tStart, tAfterReset)
                + " vanilla=" + msBetween(tAfterReset, tAfterVanilla)
                + " mod=" + msBetween(tAfterVanilla, tAfterModRead)
                + " enable=" + msBetween(tAfterModRead, tAfterEnable)
                + " collect=" + msBetween(tAfterEnable, tEnd)
                + " | " + com.corrodinggames.rts.gameFramework.file.FileHelper.consumeIoDiag()
                + " | phases: " + modPhases;
        loadedModDir = modDir.getAbsoluteFile();
        loadedModInfo = modInfo;
        return new LoadResult(modInfo, all, active, lastError, timing);
    }

    /** 供宿主重载后读取当前单模组信息与错误。 */
    public static ModInfo getLoadedModInfo() {
        return loadedModInfo;
    }

    public static String getLastReloadError() {
        return lastReloadError;
    }

    public static String getLastReloadReport() {
        return lastReloadReport;
    }

    public static long getReloadRevision() {
        return reloadRevision.get();
    }

    /**
     * 单模组宿主使用的快速重载路径：只重读当前模组；
     * 完整重载按文件变化/失败回滚保留旧配置，快速重载只处理场上单位并跳过未改文件。
     */
    public static synchronized void reloadHostSingleMod(boolean quick) {
        ModInfo info = loadedModInfo;
        if (info == null) return;
        try {
            if (quick) {
                CustomUnitConfigParser.reloadHostActiveModConfigs(info, quickStamps);
                CustomUnitConfig.load();
                PlayerTeam.markTeamStatsDirtyFromMetadataChange();
                GameUI.notifySelectionChanged();
            } else {
                quickStamps.clear();
                String modPath = info.sourceFolder;
                if ((modPath == null || modPath.isEmpty()) && loadedModDir != null) {
                    modPath = isRealAndroidRuntime()
                            ? "/[INTERNAL-PATH]/" + loadedModDir.getAbsolutePath()
                            : loadedModDir.getName();
                }
                CustomUnitConfigParser.reloadHostAllModConfigs(info, modPath);
            }
        } catch (Throwable t) {
            info.errors.clear();
            info.errors.add((quick ? "快速重载失败：" : "重载失败：")
                    + (t.getMessage() != null ? t.getMessage() : t.toString()));
            info.firstError = null;
            info.firstWarning = null;
        } finally {
            notifyModsReloaded(quick, 0, 0);
        }
    }

    /**
     * 原版 ModManager.applyMods 完成后同步结果：
     * 游戏内沙盒按钮与程序内按钮都走同一条原版重载流程，统一由这里生成报告并让界面刷新底部三栏。
     */
    public static synchronized void notifyModsReloaded(boolean quick, int errorsBefore, int warningsBefore) {
        ModInfo info = loadedModInfo;
        if (info == null) return;
        if (quick) {
            int newErrors = info.errors.size() - errorsBefore;
            if (newErrors <= 0) {
                info.errors.clear();
                info.firstError = null;
            } else if (errorsBefore > 0 && info.errors.size() > errorsBefore) {
                ArrayList<String> tail = new ArrayList<>(info.errors.subList(errorsBefore, info.errors.size()));
                info.errors.clear();
                info.errors.addAll(tail);
            }
            int newWarnings = info.warnings.size() - warningsBefore;
            if (newWarnings <= 0) {
                info.warnings.clear();
                info.firstWarning = null;
            } else if (warningsBefore > 0 && info.warnings.size() > warningsBefore) {
                ArrayList<String> tail = new ArrayList<>(info.warnings.subList(warningsBefore, info.warnings.size()));
                info.warnings.clear();
                info.warnings.addAll(tail);
            }
        }
        String firstError = null;
        if (!info.errors.isEmpty()) {
            firstError = info.errors.get(0);
        } else if (info.firstError != null && !info.firstError.isEmpty()) {
            firstError = info.firstError;
        }
        String firstWarning = null;
        if (!info.warnings.isEmpty()) {
            firstWarning = info.warnings.get(0);
        } else if (info.firstWarning != null && !info.firstWarning.isEmpty()) {
            firstWarning = info.firstWarning;
        }
        String label = quick ? "快速重载" : "重载";
        String report;
        lastReloadError = firstError;
        if (firstError != null) {
            int count = info.errors.size();
            report = label + "失败：" + firstError + (count > 1 ? "（共" + count + "条错误）" : "");
        } else if (firstWarning != null) {
            int count = info.warnings.size();
            report = label + "完成，有" + count + "条警告：" + firstWarning;
        } else if (quick) {
            report = label + "完成，刷新 " + CustomUnitConfigParser.unitsRegeneratedCount + " 个场上单位";
        } else {
            report = label + "完成";
        }
        lastReloadReport = report;
        reloadRevision.incrementAndGet();
    }

    /** 重载后从原版当前配置表回读单模组结果，供界面「单位 / 错误 / 警告」列表刷新。 */
    public static synchronized LoadResult snapshotLoadedModResult() {
        ModInfo modInfo = loadedModInfo;
        if (modInfo == null) return null;
        ArrayList<CustomUnitConfig> all = new ArrayList<>();
        ArrayList<CustomUnitConfig> active = new ArrayList<>();
        synchronized (CustomUnitConfig.allConfigs) {
            for (CustomUnitConfig cfg : CustomUnitConfig.allConfigs) {
                if (cfg != null && cfg.modInfo == modInfo) all.add(cfg);
            }
        }
        for (CustomUnitConfig cfg : CustomUnitConfig.activeConfigs) {
            if (cfg != null && cfg.modInfo == modInfo) active.add(cfg);
        }
        String err = lastReloadError != null ? lastReloadError : modInfo.firstError;
        return new LoadResult(modInfo, all, active, err, "");
    }

    /** 供原版 ModManager / 编辑器动作识别当前单模组。 */
    public static void bindLoadedModToEngine(ModManager modManager) {
        if (modManager == null || loadedModInfo == null) return;
        modManager.registerHostLoadedMod(loadedModInfo);
    }

    private static String msBetween(long startNs, long endNs) {
        return String.format(java.util.Locale.US, "%.1fms", (endNs - startNs) / 1_000_000.0);
    }

    private static String snapshotPhaseTimings() {
        try {
            Class<?> phaseClass = Class.forName("com.corrodinggames.rts.game.units.custom.LoadPhase");
            java.lang.reflect.Field totalField = phaseClass.getDeclaredField("o");
            totalField.setAccessible(true);
            StringBuilder sb = new StringBuilder();
            for (Object constant : phaseClass.getEnumConstants()) {
                double value = totalField.getDouble(constant);
                if (value >= 0.05d) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(((Enum<?>) constant).name()).append('=').append(String.format(java.util.Locale.US, "%.1fms", value));
                }
            }
            return sb.length() == 0 ? "(none)" : sb.toString();
        } catch (Throwable t) {
            return "unavailable:" + t;
        }
    }
}
