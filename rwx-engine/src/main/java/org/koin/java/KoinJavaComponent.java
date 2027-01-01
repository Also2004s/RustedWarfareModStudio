package org.koin.java;

import io.github.rwx.host.HeadlessDefaults;
import org.koin.mp.KoinPlatform;

/**
 * Host-side Java bridge over the local Koin stub. Supplies the headless platform
 * defaults (PlatformBridge, PreferenceStorage, logger, ...) registered by
 * {@link HeadlessDefaults}. Contains no game rules.
 */
public final class KoinJavaComponent {
    private KoinJavaComponent() {
    }

    public static <T> T get(Class<T> clazz) {
        HeadlessDefaults.INSTANCE.install();
        try {
            return KoinPlatform.INSTANCE.getKoin().get(clazz);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static <T> T get(Class<T> clazz, String qualifier) {
        return get(clazz);
    }
}
