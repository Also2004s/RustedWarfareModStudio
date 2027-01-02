package io.github.rwx;
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
public final class LegacyAssetBridge {
    /** Host platform storage hook (e.g. Android AssetManager). Contains no game rules. */
    public interface AssetSource {
        String[] list(String prefix);
        boolean exists(String path);
        long length(String path);
        AssetInputStream open(String path);
    }
    public static volatile File rootDir = new File(System.getProperty("user.dir"));
    public static volatile File cacheDirOverride = null;
    /**
     * 运行时数据根（存档/回放/地图/崩溃日志/rtsSave 等引擎写盘落点）。
     * 宿主未设置时为 null，沿用历史行为 rootDir（模组父目录）；Android 宿主设置为
     * `<外部存储>/rustedWarfare`（原版游戏根），使全部运行时产物与原版一样落在
     * rustedWarfare 根下的对应位置（crashes.txt、saves/、replays/、maps/、units/、logs/desyncs/）。
     * 注意：模组读取仍使用 rootDir 与 modDir 的绝对路径，不随此项变化。
     */
    public static volatile File gameDataRootOverride = null;
    public static volatile AssetSource assetSource = null;
    private static final List<File> fallbackRoots = new ArrayList<>();
    private static volatile ReadSession readSession;
    private static volatile HashMap<String, Boolean> sessionAssetExists;
    private static volatile HashMap<String, String[]> sessionAssetLists;
    private LegacyAssetBridge() {}

    /**
     * Host-side per-load read cache. Built before the original parser runs and discarded right
     * after it returns; avoids thousands of redundant stat/list calls while keeping file order
     * and validation semantics identical to a normal filesystem read.
     */
    private static final class ReadSession {
        final List<String> roots = new ArrayList<>();
        final Map<String, Boolean> exists = new HashMap<>();
        final Map<String, Boolean> dirs = new HashMap<>();
        final Map<String, String[]> listings = new HashMap<>();
        final Map<String, File> files = new HashMap<>();
        final Map<String, String> lowerToPath = new HashMap<>();
        final Map<String, byte[]> textBytes;

        ReadSession(List<File> rootDirs, Map<String, byte[]> preloadedText) {
            this.textBytes = preloadedText != null ? new HashMap<>(preloadedText) : new HashMap<>();
            for (File rootDir : rootDirs) {
                if (rootDir == null) continue;
                String root = normalizeFsPath(rootDir.getAbsolutePath());
                roots.add(root);
                dirs.put(root, Boolean.TRUE);
                walk(rootDir);
            }
        }

        private void walk(File dir) {
            String dirPath = normalizeFsPath(dir.getAbsolutePath());
            File[] children = dir.listFiles();
            if (children == null) {
                listings.put(dirPath, new String[0]);
                return;
            }
            String[] names = new String[children.length];
            for (int i = 0; i < children.length; i++) names[i] = children[i].getName();
            Arrays.sort(names);
            listings.put(dirPath, names);
            for (File child : children) {
                String childPath = normalizeFsPath(child.getAbsolutePath());
                boolean isDir = child.isDirectory();
                exists.put(childPath, Boolean.TRUE);
                dirs.put(childPath, Boolean.valueOf(isDir));
                lowerToPath.put(childPath.toLowerCase(Locale.ROOT), childPath);
                if (isDir) {
                    walk(child);
                } else {
                    files.put(childPath, child);
                }
            }
        }
    }

    public static String normalizeFsPath(String path) {
        if (path == null) return "";
        String s = path.replace('\\', '/');
        while (s.contains("//")) s = s.replace("//", "/");
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    public static synchronized void beginReadSession(File rootDir, Map<String, byte[]> preloadedText) {
        if (rootDir == null) {
            beginReadSessions(null, preloadedText);
            return;
        }
        List<File> roots = new ArrayList<>();
        roots.add(rootDir);
        beginReadSessions(roots, preloadedText);
    }

    /** Multi-mod replay read session: caches every selected mod root while keeping absolute paths intact. */
    public static synchronized void beginReadSessions(List<File> rootDirs, Map<String, byte[]> preloadedText) {
        sessionAssetExists = new HashMap<>();
        sessionAssetLists = new HashMap<>();
        if (rootDirs == null || rootDirs.isEmpty()) {
            readSession = null;
            return;
        }
        readSession = new ReadSession(rootDirs, preloadedText);
    }

    public static synchronized void endReadSession() {
        readSession = null;
        sessionAssetExists = null;
        sessionAssetLists = null;
    }

    private static ReadSession sessionForPath(String path) {
        ReadSession s = readSession;
        if (s == null) return null;
        String normalized = normalizeFsPath(path);
        for (String root : s.roots) {
            if (normalized.equals(root) || normalized.startsWith(root + "/")) return s;
        }
        return null;
    }

    public static boolean isSessionPath(String path) {
        return sessionForPath(path) != null;
    }

    public static Boolean sessionFileExists(String path) {
        ReadSession s = sessionForPath(path);
        if (s == null) return null;
        String normalized = normalizeFsPath(path);
        return s.exists.containsKey(normalized) ? Boolean.TRUE : Boolean.FALSE;
    }

    public static Boolean sessionIsDirectory(String path) {
        ReadSession s = sessionForPath(path);
        if (s == null) return null;
        String normalized = normalizeFsPath(path);
        Boolean value = s.dirs.get(normalized);
        return value != null ? value : Boolean.FALSE;
    }

    public static String[] sessionListDir(String path) {
        ReadSession s = sessionForPath(path);
        if (s == null) return null;
        String normalized = normalizeFsPath(path);
        String[] listing = s.listings.get(normalized);
        return listing != null ? listing.clone() : null;
    }

    public static File sessionResolveFile(String path) {
        ReadSession s = sessionForPath(path);
        if (s == null) return null;
        String normalized = normalizeFsPath(path);
        File direct = s.files.get(normalized);
        if (direct != null) return direct;
        if (s.dirs.containsKey(normalized)) return new File(normalized);
        // Preserve the original createFileCaseInsensitive behaviour for paths under this mod.
        String actual = s.lowerToPath.get(normalized.toLowerCase(Locale.ROOT));
        if (actual == null) return null;
        File file = s.files.get(actual);
        return file != null ? file : new File(actual);
    }

    public static byte[] sessionTextBytes(String path) {
        ReadSession s = sessionForPath(path);
        if (s == null) return null;
        return s.textBytes.get(normalizeFsPath(path));
    }
    public static void setStorageRoot(File dir) { rootDir = dir; }
    public static void addFallbackRoot(File dir) { if (dir != null) fallbackRoots.add(dir); }
    public static void clearFallbackRoots() { fallbackRoots.clear(); }
    public static void setAssetSource(AssetSource source) { assetSource = source; }
    public static void setCacheDir(File dir) { cacheDirOverride = dir; }
    public static void setGameDataRoot(File dir) { gameDataRootOverride = dir; }
    /** 运行时数据根：宿主传入的 gameDataRootOverride，未设置时退回 rootDir。 */
    public static File gameDataRoot() { return gameDataRootOverride != null ? gameDataRootOverride : rootDir; }
    /** 外部存储根（原版 rtsSave.bak 等使用）：宿主通过系统属性 rwx.externalStorage 指定。 */
    public static void setExternalStorageProperty(File dir) {
        if (dir != null) System.setProperty("rwx.externalStorage", dir.getAbsolutePath());
    }
    public static File cacheDir() { return cacheDirOverride != null ? cacheDirOverride : new File(System.getProperty("java.io.tmpdir")); }
    public static File localDir() { return gameDataRoot(); }
    public static File storageRootDir() { return rootDir; }
    /** Same normalization as original PlatformBridge.kt trimAssetPath(): trim, Windows separators to '/', drop trailing '/'. */
    public static String normalizeAssetPath(String path) {
        if (path == null) return "";
        String s = path.trim().replace('\\', '/');
        while (s.endsWith("/") && !s.isEmpty()) s = s.substring(0, s.length() - 1);
        return s;
    }
    private static File resolve(String path) {
        String normalized = normalizeAssetPath(path);
        if (normalized.isEmpty()) return rootDir;
        File direct = new File(normalized);
        if (direct.isAbsolute()) return direct;
        File f = new File(rootDir, normalized);
        if (f.isFile()) return f;
        for (File r : fallbackRoots) {
            File g = new File(r, normalized);
            if (g.isFile()) return g;
        }
        return f;
    }
    public static String[] listAssets(String prefix) {
        String normalized = normalizeAssetPath(prefix);
        HashMap<String, String[]> listCache = sessionAssetLists;
        if (listCache != null) {
            String[] cached = listCache.get(normalized);
            if (cached != null) return cached.clone();
        }
        Set<String> out = new LinkedHashSet<>();
        if (!normalized.isEmpty()) {
            File direct = new File(normalized);
            if (direct.isAbsolute()) {
                File session = sessionResolveFile(normalized);
                if (session != null && session.isDirectory()) {
                    String[] cachedListing = sessionListDir(normalized);
                    if (cachedListing != null) return cachedListing;
                }
                String[] l = direct.list();
                String[] result = l == null ? new String[0] : l;
                if (listCache != null) listCache.put(normalized, result.clone());
                return result;
            }
        }
        File f = new File(rootDir, normalized);
        String[] l = f.list();
        if (l != null) for (String s : l) out.add(s);
        for (File r : fallbackRoots) {
            File g = new File(r, normalized);
            String[] gl = g.list();
            if (gl != null) for (String s : gl) out.add(s);
        }
        AssetSource src = assetSource;
        if (src != null) {
            String[] sl = src.list(normalized);
            if (sl != null) for (String s : sl) out.add(s);
        }
        String[] result = out.toArray(new String[0]);
        if (listCache != null) listCache.put(normalized, result.clone());
        return result;
    }
    public static boolean assetExists(String path) {
        String normalized = normalizeAssetPath(path);
        HashMap<String, Boolean> existsCache = sessionAssetExists;
        if (existsCache != null) {
            Boolean cached = existsCache.get(normalized);
            if (cached != null) return cached.booleanValue();
        }
        boolean exists = resolve(normalized).isFile();
        if (!exists) {
            AssetSource src = assetSource;
            exists = src != null && src.exists(normalized);
        }
        if (existsCache != null) existsCache.put(normalized, Boolean.valueOf(exists));
        return exists;
    }
    public static long assetLength(String path) {
        String normalized = normalizeAssetPath(path);
        File f = resolve(normalized);
        if (f.isFile()) return f.length();
        AssetSource src = assetSource;
        return src != null ? src.length(normalized) : -1L;
    }
    public static AssetInputStream openAsset(String path) {
        String normalized = normalizeAssetPath(path);
        try {
            File f = resolve(normalized);
            if (f.isFile()) {
                byte[] text = sessionTextBytes(f.getAbsolutePath());
                if (text != null) return new AssetInputStream(new java.io.ByteArrayInputStream(text), "assets/" + normalized, normalized);
                return new AssetInputStream(new FileInputStream(f), "assets/" + normalized, normalized);
            }
            AssetSource src = assetSource;
            if (src != null) return src.open(normalized);
            return null;
        } catch (Exception e) { return null; }
    }
}