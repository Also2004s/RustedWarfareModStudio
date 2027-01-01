// Host boundary: stdout AppLogger for the headless engine.
package io.github.rwx.host

import io.github.rwx.AppLogger

object HeadlessAppLogger : AppLogger {
    override fun debug(tag: String?, message: String) {
        System.out.println("[DEBUG] ${tag ?: ""} $message")
    }

    override fun info(tag: String?, message: String) {
        System.out.println("[INFO] ${tag ?: ""} $message")
    }

    override fun warn(tag: String?, message: String, throwable: Throwable?) {
        System.err.println("[WARN] ${tag ?: ""} $message")
        throwable?.printStackTrace(System.err)
    }

    override fun error(tag: String?, message: String, throwable: Throwable?) {
        System.err.println("[ERROR] ${tag ?: ""} $message")
        throwable?.printStackTrace(System.err)
    }
}
