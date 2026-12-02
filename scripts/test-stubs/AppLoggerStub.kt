package com.openminis.app.logging

/**
 * JVM stub for AppLogger. The real one drags in LogcatTailer / android.util
 * plumbing that kotlinc cannot type-infer against android.jar stubs
 * ("cannot infer type for this parameter" on the LogcatTailer lambda).
 * Sub-agent JVM tests only need the logging surface to exist, so this
 * no-op object stands in. Keep signatures in sync with the real object.
 */
object AppLogger {
    fun debug(category: String, message: String) {}
    fun info(category: String, message: String) {}
    fun warning(category: String, message: String) {}
    fun error(category: String, message: String) {}
    fun error(category: String, message: String, t: Throwable) {}
}
