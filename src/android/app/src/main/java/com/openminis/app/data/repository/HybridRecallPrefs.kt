package com.openminis.app.data.repository

import android.content.Context
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Device-only, opt-in. Never pass scoped files to the inference session. */
internal object HybridRecallPrefs {
    private const val KEY = "local_bge.enabled"
    private val guard = ReentrantLock()
    private var model: LocalBge? = null
    private var failed = false
    private val disposer by lazy { Executors.newSingleThreadExecutor() }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("minis_intent_prefs", Context.MODE_PRIVATE)
    fun enabled(context: Context) = prefs(context).getBoolean(KEY, false)

    fun setEnabled(context: Context, on: Boolean) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY, on).apply()
        if (!on) disposer.execute {
            guard.withLock {
                val old = model
                model = null
                failed = false
                try { old?.close() } catch (_: Exception) { /* already detached */ }
            }
        }
    }

    /** Lazy loading on the caller's IO dispatcher. Busy, low-memory and failed loads fall back to lexical only. */
    fun scorer(context: Context): RecallSimilarity {
        val app = context.applicationContext
        return RecallSimilarity { query, records ->
            if (!enabled(app) || !guard.tryLock()) return@RecallSimilarity FloatArray(0)
            try {
                if (failed || !enabled(app)) return@RecallSimilarity FloatArray(0)
                val active = model ?: try {
                    val vm = Runtime.getRuntime()
                    if (vm.maxMemory() - vm.totalMemory() + vm.freeMemory() < 64L * 1024 * 1024) {
                        return@RecallSimilarity FloatArray(0)
                    }
                    LocalBge.load { app.assets.open("recall/$it") }.also { model = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                    return@RecallSimilarity FloatArray(0)
                } catch (_: LinkageError) {
                    failed = true
                    return@RecallSimilarity FloatArray(0)
                }
                active.scores(query, records).takeIf { enabled(app) } ?: FloatArray(0)
            } catch (_: OutOfMemoryError) {
                failed = true
                FloatArray(0)
            } finally {
                guard.unlock()
            }
        }
    }
}
